<div dir="rtl">

# دلو لويندوز

مدير تنزيل مجاني ومفتوح المصدر لويندوز 10 و11، بالعربية والإنجليزية، ومعه إضافة لكروم وإيدج وفايرفوكس.

- الموقع والتحميل: <https://dalw.khaledidrees.com/windows/>
- إضافة المتصفح: <https://dalw.khaledidrees.com/extension/>
- تطبيق الأندرويد: الفرع `main`

الرخصة MIT، ونصها وأصحاب الحقوق في ملف `LICENSE`، والمكونات الأخرى في `THIRD_PARTY.md`.

</div>

## Build

```
cd app && npm ci && cd ../extension && npm ci && npm run build && cd ..
node scripts/build-sidecar.mjs --target x86_64-pc-windows-msvc
cd app && npx tauri build --bundles nsis
```

Details are in `BUILD.md`. Updates are signed; forks must set their own `plugins.updater` key and endpoint.
