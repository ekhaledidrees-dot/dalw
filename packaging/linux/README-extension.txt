Dalw browser extension
=======================

  Chrome / Edge / Brave / Opera / Vivaldi / Helium / Chromium
    Add it from the Chrome Web Store (it updates by itself):
    https://dalw.khaledidrees.com/extension/
    Click "Add to Chrome" (Brave: "Add to Brave"), then "Add extension".
    Added Dalw by hand before? Remove that copy on chrome://extensions first.

  Firefox / Zen (Dalw isn't in Firefox Add-ons yet)
    about:debugging#/runtime/this-firefox -> "Load Temporary Add-on" -> manifest.json
    in the `firefox` folder Dalw shows in Settings -> Browser integration:

      deb / rpm   /usr/lib/Dalw/extension
      AppImage    ~/.local/share/dalw/extension (Dalw copies it there: the AppImage's own
                  files move to a new place every time it starts)

    or dalw-firefox.zip from the release page, unzipped into a folder that stays.

Dalw registers its native messaging host automatically. Open Dalw -> Settings ->
Browser integration to check the status or repair it with one click.
