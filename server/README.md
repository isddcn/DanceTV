# DanceTV server

Use HTTPS. Serve each component on a separate host or path. Keep data, backups and secrets outside the document root. Restrict admin routes and first setup to trusted operators.

1. Serve jdtv with PHP 8.2+, PDO SQLite, mbstring, GD, fileinfo and curl. Set JDTV_DATA_DIR to an absolute writable private directory. Set JDTV_INITIAL_PASSWORD to a unique random password (16–72 bytes) in PHP's environment. Initialize via app.php?action=admin as root, change the password and remove the environment variable. Populate your own catalog. No production records are included.
2. Configure the client API with https://example.org/jdtv/api/default.php. Check the public rankings in jdtv/index.html. Optional IP geolocation is disabled unless JDTV_IP_GEO=1.
3. For a separate leaderboard mirror serve leaderboard with PHP, set JDTV_BOARD_DATA to a different private directory and finish setup via ?action=admin before opening access.
4. Optional web controller: set JDTV_RELAY_ENABLED=1 on the API. Install relay/requirements.txt in a virtual environment, set DTV_RELAY_POLICY_URL=https://example.org/jdtv/api/default.php?action=relay_status and run python wmrelay.py. Serve relay/index.html over HTTPS and proxy WebSocket upgrades on /wmrelay to 127.0.0.1:8899. Keep the upstream port private.
