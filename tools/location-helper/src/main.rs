use idevice::core_device_proxy::CoreDeviceProxy;
use idevice::dvt::message::{AuxValue, Message};
use idevice::dvt::remote_server::{Channel, RemoteServerClient};
use idevice::pairing_file::PairingFile;
use idevice::provider::{IdeviceProvider, RsdProvider, TcpProvider};
use idevice::remote_pairing::{
    PAIRABLE_HOST_SERVICE_TYPE, PairableHost, PairableHostInfo, RemotePairingClient, RpPairingFile,
    RpPairingSocket, connect_tls_psk_tunnel_native,
};
use idevice::rsd::RsdHandshake;
use idevice::usbmuxd::{Connection, UsbmuxdAddr, UsbmuxdDevice};
use idevice::{IdeviceError, IdeviceService, ReadWrite};
use plist::Value;
use sha2::{Digest, Sha256};
use std::error::Error;
use std::io::Write;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::os::unix::fs::PermissionsExt;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::time::{Duration, timeout};

const LOCATION_SERVICE: &str = "com.apple.instruments.server.services.LocationSimulation";
const SET_METHOD: &str = "simulateLocationWithLatitude:longitude:";
const CLEAR_METHOD: &str = "stopLocationSimulation";

type HelperResult<T> = Result<T, Box<dyn Error + Send + Sync>>;

#[tokio::main]
async fn main() {
    let code = match run().await {
        Ok(()) => 0,
        Err(error) => {
            eprintln!("location-helper: {error}");
            1
        }
    };
    std::process::exit(code);
}

async fn run() -> HelperResult<()> {
    let arguments: Vec<String> = std::env::args().collect();
    if arguments.len() == 3 && arguments[1] == "serve" && arguments[2] == "usb" {
        return serve_usb().await;
    }
    if arguments.len() == 5 && arguments[1] == "serve" && arguments[2] == "tcp" {
        return serve_tcp(&arguments[3], &arguments[4]).await;
    }
    if arguments.len() == 4 && arguments[1] == "serve" && arguments[2] == "wifi" {
        return serve_wifi(&arguments[3]).await;
    }
    if (arguments.len() == 5 || arguments.len() == 6)
        && arguments[1] == "serve"
        && arguments[2] == "rp"
    {
        let pairing_path = &arguments[4];
        let port = if arguments.len() == 6 {
            arguments[5]
                .parse::<u16>()
                .map_err(|_| "invalid remote-pairing port")?
        } else {
            49_152
        };
        return serve_remote_pairing(&arguments[3], pairing_path, port).await;
    }
    if arguments.len() == 3 && arguments[1] == "pair" {
        return pair_host(&arguments[2]).await;
    }
    eprintln!(
        "usage: {} serve usb | {} serve tcp <device-ip> <pairing-file> | {} serve wifi <pairing-file> | {} serve rp <device-ip> <rp-pairing-file> [port] | {} pair <rp-pairing-output>",
        arguments[0], arguments[0], arguments[0], arguments[0], arguments[0]
    );
    Err("invalid arguments".into())
}

async fn write_pairing_file_securely(pairing_file: &RpPairingFile, path: &str) -> HelperResult<()> {
    pairing_file.write_to_file(path).await?;
    let mut permissions = tokio::fs::metadata(path).await?.permissions();
    permissions.set_mode(0o600);
    tokio::fs::set_permissions(path, permissions).await?;
    Ok(())
}

async fn serve_usb() -> HelperResult<()> {
    let mux_address = UsbmuxdAddr::from_env_var()?;
    let mut mux = mux_address.connect(0).await?;
    let devices = mux.get_devices().await?;
    let device = single_usb_device(&devices)?;
    let provider = device.to_provider(mux_address, "LocationLabValidation");
    serve_with_provider(&provider).await
}

fn single_usb_device(devices: &[UsbmuxdDevice]) -> HelperResult<UsbmuxdDevice> {
    let usb_devices: Vec<&UsbmuxdDevice> = devices
        .iter()
        .filter(|device| device.connection_type == Connection::Usb)
        .collect();
    match usb_devices.as_slice() {
        [device] => Ok((*device).clone()),
        [] => Err("no USB-connected device; attach exactly one authorized device".into()),
        _ => Err("multiple USB-connected devices; attach exactly one authorized device".into()),
    }
}

async fn serve_tcp(device_ip: &str, pairing_path: &str) -> HelperResult<()> {
    let address: IpAddr = device_ip.parse()?;
    let pairing_file = PairingFile::read_from_file(pairing_path)?;
    let provider = TcpProvider {
        addr: address,
        scope_id: None,
        pairing_file,
        label: "LocationLabValidation".to_string(),
    };
    serve_with_provider(&provider).await
}

async fn serve_wifi(pairing_path: &str) -> HelperResult<()> {
    let candidates = discover_wifi_candidates().await?;
    if candidates.is_empty() {
        return Err("iPhone not found on Wi-Fi".into());
    }

    for address in candidates {
        let pairing_file = PairingFile::read_from_file(pairing_path)?;
        let provider = TcpProvider {
            addr: IpAddr::V4(address),
            scope_id: None,
            pairing_file,
            label: "LocationLabValidation".to_string(),
        };
        let connection = timeout(Duration::from_secs(8), CoreDeviceProxy::connect(&provider)).await;
        if let Ok(Ok(proxy)) = connection {
            return serve_with_proxy(proxy).await;
        }
    }

    Err("could not establish a Lockdown session with an iPhone on Wi-Fi".into())
}

async fn discover_wifi_candidates() -> HelperResult<Vec<Ipv4Addr>> {
    let mdns = mdns_sd::ServiceDaemon::new().map_err(|_| "iPhone not found on Wi-Fi")?;
    let service_type = "_remotepairing._tcp.local.";
    let receiver = match mdns.browse(service_type) {
        Ok(receiver) => receiver,
        Err(_) => {
            let _ = mdns.shutdown();
            return Err("iPhone not found on Wi-Fi".into());
        }
    };
    let deadline = std::time::Instant::now() + Duration::from_secs(5);
    let mut addresses = Vec::new();

    loop {
        let remaining = deadline.saturating_duration_since(std::time::Instant::now());
        if remaining.is_zero() {
            break;
        }
        match timeout(remaining, receiver.recv_async()).await {
            Ok(Ok(mdns_sd::ServiceEvent::ServiceResolved(service))) => {
                let remaining = 256_usize.saturating_sub(addresses.len());
                addresses.extend(service.get_addresses_v4().into_iter().take(remaining));
            }
            Ok(Ok(_)) => {}
            _ => break,
        }
    }

    let _ = mdns.stop_browse(service_type);
    let _ = mdns.shutdown();
    let mut candidates = ordered_wifi_candidates(addresses);
    candidates.truncate(16);
    Ok(candidates)
}

fn ordered_wifi_candidates(addresses: impl IntoIterator<Item = Ipv4Addr>) -> Vec<Ipv4Addr> {
    let mut addresses: Vec<_> = addresses.into_iter().collect();
    addresses.sort_unstable();
    addresses.dedup();
    addresses
}

async fn pair_host(output_path: &str) -> HelperResult<()> {
    let listener = TcpListener::bind((Ipv4Addr::UNSPECIFIED, 0)).await?;
    let port = listener.local_addr()?.port();
    let host_name = "LocationLab";
    let model = "Mac17,7";
    let mut pairing_file = if tokio::fs::try_exists(output_path).await? {
        RpPairingFile::read_from_file(output_path).await?
    } else {
        let generated = RpPairingFile::generate(host_name);
        write_pairing_file_securely(&generated, output_path).await?;
        generated
    };
    let mut host_info = PairableHostInfo::generate(host_name, model);
    let host_identity = Sha256::digest(pairing_file.private_key_bytes());
    host_info.alt_irk.copy_from_slice(&host_identity[..16]);
    let service_identifier = pairing_file.identifier.clone();
    let mdns = mdns_sd::ServiceDaemon::new()?;
    mdns.set_service_name_len_max(30)?;
    let txt = host_info.mdns_txt_records(&service_identifier);
    let properties: Vec<(&str, &str)> = txt
        .iter()
        .map(|(key, value)| (key.as_str(), value.as_str()))
        .collect();
    let service = mdns_sd::ServiceInfo::new(
        PAIRABLE_HOST_SERVICE_TYPE,
        &service_identifier,
        &format!("locationlab-{}.local.", &service_identifier[..8]),
        "",
        port,
        &properties[..],
    )?
    .enable_addr_auto();
    mdns.register(service)?;
    println!("pairing-ready port={port}");
    println!(
        "On an iOS/iPadOS 27+ device with Developer Mode enabled, open Settings → Developer → Paired Macs and choose this host."
    );
    std::io::stdout().flush().ok();

    let (stream, peer_address) = listener.accept().await?;
    let socket = RpPairingSocket::new_device(stream);
    let mut host = PairableHost::new(socket, host_info);
    let _peer = host
        .accept(&mut pairing_file, |pin| async move {
            println!("pairing-pin {pin}");
            std::io::stdout().flush().ok();
        })
        .await?;
    write_pairing_file_securely(&pairing_file, output_path).await?;
    println!("pairing-peer-ip {}", peer_address.ip());
    println!("pairing-complete");
    Ok(())
}

async fn discover_remote_pairing_port(address: IpAddr, fallback_port: u16) -> u16 {
    let IpAddr::V4(target) = address else {
        return fallback_port;
    };
    let Ok(mdns) = mdns_sd::ServiceDaemon::new() else {
        return fallback_port;
    };
    let Ok(receiver) = mdns.browse("_remotepairing._tcp.local.") else {
        return fallback_port;
    };
    let deadline = std::time::Instant::now() + Duration::from_secs(3);
    loop {
        let remaining = deadline.saturating_duration_since(std::time::Instant::now());
        if remaining.is_zero() {
            return fallback_port;
        }
        let event = match timeout(remaining, receiver.recv_async()).await {
            Ok(Ok(event)) => event,
            _ => return fallback_port,
        };
        if let mdns_sd::ServiceEvent::ServiceResolved(resolved) = event {
            if resolved.port != 0 && resolved.get_addresses_v4().contains(&target) {
                return resolved.port;
            }
        }
    }
}

async fn serve_remote_pairing(
    device_ip: &str,
    pairing_path: &str,
    fallback_port: u16,
) -> HelperResult<()> {
    let address: IpAddr = device_ip.parse()?;
    let port = discover_remote_pairing_port(address, fallback_port).await;
    let mut pairing_file = RpPairingFile::read_from_file(pairing_path).await?;
    let pairing_addr = SocketAddr::new(address, port);
    let stream = TcpStream::connect(pairing_addr).await?;
    let socket = RpPairingSocket::new(stream);
    let mut client = RemotePairingClient::new(socket, "LocationLabValidation");
    // This service path is for an already paired host. Never silently fall back to a
    // fixed-PIN pairing attempt here; initial user-consented pairing is `pair_host`.
    client.attempt_pair_verify().await?;
    client.validate_pairing(&mut pairing_file).await?;
    write_pairing_file_securely(&pairing_file, pairing_path).await?;

    let tunnel_port = client.create_tcp_listener().await?;
    let tunnel_stream = TcpStream::connect(SocketAddr::new(address, tunnel_port)).await?;
    let tunnel = connect_tls_psk_tunnel_native(tunnel_stream, client.encryption_key()).await?;
    let client_ip: IpAddr = tunnel.info.client_address.parse()?;
    let server_ip: IpAddr = tunnel.info.server_address.parse()?;
    let rsd_port = tunnel.info.server_rsd_port;
    let mtu = tunnel.info.mtu as usize;
    let raw = tunnel.into_inner();
    let mut adapter = idevice::tcp::adapter::Adapter::new(Box::new(raw), client_ip, server_ip);
    let mss = mtu.min(8192).saturating_sub(60);
    if mss == 0 {
        return Err("invalid tunnel MTU".into());
    }
    adapter.set_mss(mss);
    let handle = adapter.to_async_handle();
    serve_with_tunnel(handle, rsd_port).await
}

async fn serve_with_provider(provider: &dyn IdeviceProvider) -> HelperResult<()> {
    let proxy = CoreDeviceProxy::connect(provider).await?;
    serve_with_proxy(proxy).await
}

async fn serve_with_proxy(proxy: CoreDeviceProxy) -> HelperResult<()> {
    let rsd_port = proxy.tunnel_info().server_rsd_port;
    let adapter = proxy.create_software_tunnel()?;
    let handle = adapter.to_async_handle();
    serve_with_tunnel(handle, rsd_port).await
}

async fn serve_with_tunnel(
    mut handle: idevice::tcp::handle::AdapterHandle,
    rsd_port: u16,
) -> HelperResult<()> {
    let rsd_stream = handle.connect_to_service_port(rsd_port).await?;
    let mut handshake = RsdHandshake::new(rsd_stream).await?;
    if !handshake
        .services
        .contains_key("com.apple.instruments.dtservicehub")
    {
        return Err(IdeviceError::ServiceNotFound.into());
    }

    let mut remote: RemoteServerClient<Box<dyn ReadWrite>> = handshake.connect(&mut handle).await?;
    remote.read_message(0).await?;

    let mut stdout = tokio::io::stdout();
    {
        let mut channel = remote.make_channel(LOCATION_SERVICE).await?;
        stdout.write_all(b"ready\n").await?;
        stdout.flush().await?;

        let mut lines = BufReader::new(tokio::io::stdin()).lines();
        while let Some(line) = lines.next_line().await? {
            let mut parts = line.split_whitespace();
            match parts.next() {
                Some("set") => {
                    let result = parse_coordinate(parts.next(), parts.next()).and_then(
                        |(latitude, longitude)| {
                            if parts.next().is_some() {
                                Err("unexpected argument".to_string())
                            } else {
                                Ok((latitude, longitude))
                            }
                        },
                    );
                    match result {
                        Ok((latitude, longitude)) => {
                            write_operation_result(
                                &mut stdout,
                                "set",
                                set_location(&mut channel, latitude, longitude).await,
                            )
                            .await?;
                        }
                        Err(_) => {
                            stdout.write_all(b"set-error invalid-coordinate\n").await?;
                        }
                    }
                }
                Some("clear") if parts.next().is_none() => {
                    write_operation_result(
                        &mut stdout,
                        "clear",
                        clear_location(&mut channel).await,
                    )
                    .await?;
                }
                Some("close") if parts.next().is_none() => {
                    stdout.write_all(b"closed\n").await?;
                    stdout.flush().await?;
                    break;
                }
                Some(_) | None => {
                    stdout.write_all(b"error invalid-command\n").await?;
                }
            }
            stdout.flush().await?;
        }
    }

    drop(remote);
    drop(handshake);
    drop(handle);
    Ok(())
}

fn parse_coordinate(latitude: Option<&str>, longitude: Option<&str>) -> Result<(f64, f64), String> {
    let latitude = latitude
        .and_then(|value| value.parse::<f64>().ok())
        .filter(|value| value.is_finite() && (-90.0..=90.0).contains(value));
    let longitude = longitude
        .and_then(|value| value.parse::<f64>().ok())
        .filter(|value| value.is_finite() && (-180.0..=180.0).contains(value));
    match (latitude, longitude) {
        (Some(latitude), Some(longitude)) => Ok((latitude, longitude)),
        _ => Err("invalid coordinate".to_string()),
    }
}

async fn set_location(
    channel: &mut Channel<'_, Box<dyn ReadWrite>>,
    latitude: f64,
    longitude: f64,
) -> Result<bool, IdeviceError> {
    channel
        .call_method(
            Some(Value::String(SET_METHOD.into())),
            Some(vec![
                AuxValue::archived_value(latitude),
                AuxValue::archived_value(longitude),
            ]),
            true,
        )
        .await?;
    let reply = channel.read_message().await?;
    Ok(empty_success_reply(&reply))
}

async fn clear_location(
    channel: &mut Channel<'_, Box<dyn ReadWrite>>,
) -> Result<bool, IdeviceError> {
    channel
        .call_method(Some(Value::String(CLEAR_METHOD.into())), None, true)
        .await?;
    let reply = channel.read_message().await?;
    Ok(empty_success_reply(&reply))
}

fn empty_success_reply(reply: &Message) -> bool {
    let empty_raw_data = reply
        .raw_data
        .as_deref()
        .map(|bytes| bytes.is_empty())
        .unwrap_or(true);
    reply.aux.is_none() && reply.data.is_none() && empty_raw_data
}

async fn write_operation_result(
    stdout: &mut tokio::io::Stdout,
    operation: &str,
    result: Result<bool, IdeviceError>,
) -> HelperResult<()> {
    match result {
        Ok(true) => {
            stdout
                .write_all(format!("{operation}-service-acknowledged\n").as_bytes())
                .await?;
        }
        Ok(false) => {
            stdout
                .write_all(format!("{operation}-transport-complete\n").as_bytes())
                .await?;
        }
        Err(error) => {
            eprintln!("{operation} failed: {error}");
            stdout
                .write_all(format!("{operation}-error transport-failed\n").as_bytes())
                .await?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{IpAddr, Ipv4Addr};

    fn device(connection_type: Connection, device_id: u32) -> UsbmuxdDevice {
        UsbmuxdDevice {
            connection_type,
            udid: format!("synthetic-{device_id}"),
            device_id,
        }
    }

    #[test]
    fn single_usb_device_accepts_exactly_one_usb_device() {
        let devices = vec![
            device(
                Connection::Network(IpAddr::V4(Ipv4Addr::new(192, 0, 2, 10))),
                7,
            ),
            device(Connection::Usb, 8),
        ];
        let selected = single_usb_device(&devices).expect("one USB device");
        assert_eq!(selected.device_id, 8);
    }

    #[test]
    fn single_usb_device_rejects_network_only_devices() {
        let devices = vec![device(
            Connection::Network(IpAddr::V4(Ipv4Addr::new(192, 0, 2, 10))),
            7,
        )];
        assert!(single_usb_device(&devices).is_err());
    }

    #[test]
    fn single_usb_device_rejects_multiple_usb_devices() {
        let devices = vec![device(Connection::Usb, 7), device(Connection::Usb, 8)];
        assert!(single_usb_device(&devices).is_err());
    }

    #[test]
    fn wifi_candidates_are_sorted_and_deduplicated() {
        let candidates = ordered_wifi_candidates([
            Ipv4Addr::new(10, 0, 0, 3),
            Ipv4Addr::new(10, 0, 0, 1),
            Ipv4Addr::new(10, 0, 0, 3),
            Ipv4Addr::new(10, 0, 0, 2),
        ]);

        assert_eq!(
            candidates,
            vec![
                Ipv4Addr::new(10, 0, 0, 1),
                Ipv4Addr::new(10, 0, 0, 2),
                Ipv4Addr::new(10, 0, 0, 3),
            ]
        );
    }

    #[tokio::test]
    async fn pairing_file_write_is_owner_only() {
        let path = std::env::temp_dir().join(format!(
            "locationlab-test-pairing-{}-{}.pairing",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .expect("time")
                .as_nanos()
        ));
        let path_text = path.to_string_lossy().into_owned();
        let pairing = RpPairingFile::generate("LocationLabTest");
        write_pairing_file_securely(&pairing, &path_text)
            .await
            .expect("write pairing");
        let mode = std::fs::metadata(&path)
            .expect("metadata")
            .permissions()
            .mode()
            & 0o777;
        assert_eq!(mode, 0o600);
        let _ = std::fs::remove_file(path);
    }
}
