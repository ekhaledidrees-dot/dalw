#!/bin/sh
# Dalw pre-remove: delete the system-wide native messaging manifests.
for f in /etc/opt/chrome/native-messaging-hosts/com.khaled.dalw.host.json \
         /etc/chromium/native-messaging-hosts/com.khaled.dalw.host.json \
         /etc/opt/edge/native-messaging-hosts/com.khaled.dalw.host.json \
         /usr/lib/mozilla/native-messaging-hosts/com.khaled.dalw.host.json \
         /usr/lib64/mozilla/native-messaging-hosts/com.khaled.dalw.host.json; do
  rm -f "$f"
done
exit 0
