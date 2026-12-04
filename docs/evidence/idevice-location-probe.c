// Development-only compile/operator probe for macOS operators.
// Build against the reviewed idevice revision documented in launch-device.md.
// This one-shot probe intentionally prints transport-complete, not service-acknowledged;
// it is not a validated DeveloperTransport and does not preserve the required long-lived session.

#include "idevice.h"
#include <arpa/inet.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
  RemoteServerHandle *remote;
  LocationSimulationHandle *location;
} LocationSession;

static int fail_error(const char *label, IdeviceFfiError *err) {
  fprintf(stderr, "%s: [%d] %s\n", label, err->code, err->message);
  idevice_error_free(err);
  return 1;
}

static int open_session(const char *device_ip, const char *pairing_path,
                        LocationSession *session) {
  struct sockaddr_in addr;
  memset(&addr, 0, sizeof(addr));
  addr.sin_family = AF_INET;
  addr.sin_port = htons(LOCKDOWN_PORT);
  if (inet_pton(AF_INET, device_ip, &addr.sin_addr) != 1) {
    fprintf(stderr, "invalid IPv4 address\n");
    return 1;
  }

  IdevicePairingFile *pairing = NULL;
  IdeviceFfiError *err = idevice_pairing_file_read(pairing_path, &pairing);
  if (err) return fail_error("pairing read", err);

  IdeviceProviderHandle *provider = NULL;
  err = idevice_tcp_provider_new((struct sockaddr *)&addr, pairing,
                                 "LocationLabValidation", &provider);
  if (err) return fail_error("provider", err);

  CoreDeviceProxyHandle *core_device = NULL;
  err = core_device_proxy_connect(provider, &core_device);
  idevice_provider_free(provider);
  if (err) return fail_error("core device connect", err);

  uint16_t rsd_port = 0;
  err = core_device_proxy_get_server_rsd_port(core_device, &rsd_port);
  if (err) return fail_error("rsd port", err);

  AdapterHandle *adapter = NULL;
  err = core_device_proxy_create_tcp_adapter(core_device, &adapter);
  if (err) return fail_error("adapter", err);

  ReadWriteOpaque *stream = NULL;
  err = adapter_connect(adapter, rsd_port, &stream);
  if (err) return fail_error("adapter connect", err);

  RsdHandshakeHandle *handshake = NULL;
  err = rsd_handshake_new(stream, &handshake);
  if (err) return fail_error("rsd handshake", err);

  err = remote_server_connect_rsd(adapter, handshake, &session->remote);
  if (err) return fail_error("remote server", err);

  err = location_simulation_new(session->remote, &session->location);
  if (err) return fail_error("location service", err);
  return 0;
}

int main(int argc, char **argv) {
  if (argc < 4) {
    fprintf(stderr, "probe usage: %s prepare|clear <device-ip> <pairing-file> | set <device-ip> <pairing-file> <lat,lon>\n", argv[0]);
    return 2;
  }
  const char *action = argv[1];
  const char *device_ip = argv[2];
  const char *pairing_path = argv[3];
  LocationSession session = {0};
  if (open_session(device_ip, pairing_path, &session) != 0) return 1;

  IdeviceFfiError *err = NULL;
  if (strcmp(action, "prepare") == 0) {
    // Opening the channel is the preparation check.
  } else if (strcmp(action, "set") == 0 && argc == 5) {
    double latitude = 0, longitude = 0;
    if (sscanf(argv[4], "%lf,%lf", &latitude, &longitude) != 2) {
      fprintf(stderr, "invalid coordinate\n");
      return 2;
    }
    err = location_simulation_set(session.location, latitude, longitude);
  } else if (strcmp(action, "clear") == 0 && argc == 4) {
    err = location_simulation_clear(session.location);
  } else {
    fprintf(stderr, "invalid action or argument count\n");
    return 2;
  }

  if (err) return fail_error("location operation", err);
  location_simulation_free(session.location);
  remote_server_free(session.remote);
  puts("transport-complete");
  return 0;
}
