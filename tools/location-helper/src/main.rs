use idevice::core_device_proxy::CoreDeviceProxy;
use idevice::dvt::message::{AuxValue, Message};
use idevice::dvt::remote_server::{Channel, RemoteServerClient};
use idevice::pairing_file::PairingFile;
use idevice::provider::{IdeviceProvider, RsdProvider, TcpProvider};
use idevice::rsd::RsdHandshake;
use idevice::usbmuxd::{Connection, UsbmuxdAddr, UsbmuxdDevice};
use idevice::{IdeviceError, IdeviceService, ReadWrite};
use plist::Value;
use std::error::Error;
use std::net::IpAddr;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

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
    eprintln!(
        "usage: {} serve usb | {} serve tcp <device-ip> <pairing-file>",
        arguments[0], arguments[0]
    );
    Err("invalid arguments".into())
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

async fn serve_with_provider(provider: &dyn IdeviceProvider) -> HelperResult<()> {
    let proxy = CoreDeviceProxy::connect(provider).await?;
    let rsd_port = proxy.tunnel_info().server_rsd_port;
    let adapter = proxy.create_software_tunnel()?;
    let mut handle = adapter.to_async_handle();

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
}
