# Third-party notices

## rp_server protobuf IDL

`protocol/src/main/proto/roboparty/v1/*.proto` are copied verbatim from
`bangeek/roboparty_rp_server` at commit `55b827f7e801a05313ee4d9a7aad67577423665a`.

They carry the original headers:

```
SPDX-License-Identifier: GPL-3.0
Copyright (C) 2026 mustaf-osman (https://github.com/mustaf-osman)
Copyright (C) 2026 wentywenty (https://github.com/wentywenty)
```

The project LICENSE remains MIT for original code; these schema files are distributed under
their stated GPL-3.0 terms. Generated Kotlin sources under `protocol/build/generated/source/wire`
are derived from these schema files and are excluded from the JaCoCo coverage gate.
