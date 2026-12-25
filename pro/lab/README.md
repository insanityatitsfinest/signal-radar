# SignalRadar Pro companion

The Android app works without this server. You can use a Home Assistant HTTPS webhook directly in Lab, or run this collector on the Windows Docker Desktop host for a multi-device dashboard. Each device needs its own alias. Reports contain device alias, battery percentage and temperature, thermal level, free RAM, default connection type, Android validation status and power saver state. No remote commands are accepted.

## Windows setup

From the pro/lab folder on the signalradar-pro branch, open PowerShell. For a first installation with no existing .env file run

```powershell
New-Item -Type Directory -Force data
$bytes = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
"RADAR_TOKEN=$([Convert]::ToBase64String($bytes))" | Set-Content -Encoding ascii .env
docker compose up --build -d
```

Open http://127.0.0.1:8787 on the host. Paste the token value from .env. Keep that file private. The token permits reading and submitting health data for every device. The service listens on loopback through Docker. Use your private reverse proxy with trusted HTTPS for phone access, forwarding the Authorization header. Keep the proxy on your private network. In Pro open Home → Lab, enter the private HTTPS URL ending in /health, enter the same token, review the preview, and tap Send once. Sync runs once per minute while Lab remains visible. Use a separate dashboard browser on the desktop. The page refreshes every 30 seconds. SQLite prunes data older than 30 days on the next upload. The page reads the newest 1,000 samples across all devices.

## Optional Docker metrics

Run this command on the host from this folder or schedule it every minute. The dashboard ignores data older than five minutes. No Docker socket is mounted.

```powershell
docker stats --no-stream --format '{{json .}}' | Set-Content -Encoding utf8 data/docker.jsonl
```

## MQTT and S24 alerts

Add MQTT_HOST, MQTT_PORT (default 8883), MQTT_USER and MQTT_PASSWORD to .env for a trusted TLS broker, then recreate the container with docker compose up -d. Limit broker permissions to your private topics. The collector publishes retained JSON on signalradar/DEVICE/health. Broker retention is separate from SQLite. Configure Home Assistant MQTT, adapt home-assistant.yaml to the real device alias, entity IDs and mobile notification action, and install it as a package. Verify notifications with your own test event. Receiver success confirms local storage, not downstream MQTT or push delivery.

Run python -m unittest from this folder for the loopback storage test. No broker or live credentials are required.
