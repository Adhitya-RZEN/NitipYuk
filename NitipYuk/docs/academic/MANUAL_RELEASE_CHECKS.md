# Manual release checks — WP-11

All procedures use synthetic accounts and data. Keep the server on loopback unless a step explicitly requires a private LAN. Never use a public bind, real credentials, real delivery addresses, or real payments. Record date, OS/build, network topology, command, outcome, and evidence; write **NOT RUN** when the environment or participants are unavailable.

## Packaged image on a clean Windows device — NOT RUN

Use a second Windows x64 device with no JDK installed. Copy each complete folder (`NitipYukClient` and `NitipYukServer`) from `dist/wp-11/<timestamp>/images`; do not copy only the launcher executable. Start the server with a new temporary `--db` path, then start the client and connect to the server over loopback or an approved private network. Register a synthetic account, sign out, sign in again, stop and restart the server, and sign in once more. Confirm that the bundled runtime launches the UI and server without a system JDK and that the account persists in the selected SQLite file. Record the second device's Windows build and whether it had Java installed before the test. A run on the build workstation is not a clean-device result.

## AC-15 normal-LAN chat latency — NOT RUN

Place the server and at least two authenticated clients on separate devices on the same supported private IPv4 LAN. Bind to the server's private IPv4 address only and restrict any firewall allowance to the private network profile. Use synthetic accounts. Send 20 participant chat messages across the connected clients under ordinary LAN load. Measure commit-to-recipient-display time with a monotonic timer; record every sample, median, maximum, device/interface, Wi-Fi or Ethernet, isolation setting, and failures. Verify that a disconnected participant retrieves the committed history after reconnect. The target is every observed push within 2 seconds under the recorded workload. Do not count loopback samples.

## AC-17 supported private-LAN discovery — NOT RUN

Run the server with an explicit private IPv4 bind and a selected UDP discovery port. From another device on the same supported private network, request discovery. Verify the displayed candidate against the response nonce, source address, and TCP port. Select it and confirm that the form is populated without automatic connection; then explicitly connect over TCP and authenticate with a synthetic account. Repeat with UDP unavailable or a timeout and verify that manual address/port entry still connects. Record interface, firewall profile, Wi-Fi isolation, ports, results, and any malformed/timeout response. Loopback discovery evidence does not satisfy this check.

## AC-14 unaided order-creation usability — NOT RUN

Run the approved task with five real participants who have not been coached through the order screen. Give each participant the same brief scenario and fresh synthetic account. Ask them to create an order without hints. Record anonymous participant codes, success/failure, time, errors, and any assistance. The target is at least four of five successful unaided completions. Do not count developer walkthroughs or scripted automation as participants; do not collect unnecessary personal information.

## G4 and hosted CI

G4 is **NOT ASSESSABLE** until its acceptance criteria and decision procedure are supplied by the authoritative rubric. Hosted CI is **NOT RUN**; local Maven packaging does not imply a hosted job passed. Keep both statuses unchanged until directly verified.
