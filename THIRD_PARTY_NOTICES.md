# Third-party notices

Tinted is licensed under the Apache License 2.0 (see `LICENSE`).

## gitleaks rule set

`rules/gitleaks.toml` is an unmodified copy of `config/gitleaks.toml` from gitleaks. `rules/tinted-rules.json` is generated from it by `tinted rules import`.

- Repository: https://github.com/gitleaks/gitleaks
- Version and commit: v8.30.1, `83d9cd684c87d95d656c1458ef04895a7f1cbd8e`
- Vendored: 2026-11-01
- License: MIT

```
MIT License

Copyright (c) 2019 Zachary Rice

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Bundled in the dmg

The packaged app redistributes these, each with its license inside the bundle.

### Eclipse Temurin, OpenJDK 21

A runtime linked with jlink from Temurin 21.0.12+8, trimmed to `java.base`, `jdk.httpserver`, and `java.logging`, at `Tinted.app/Contents/Resources/jre`.

- Source: https://github.com/adoptium/jdk21u
- License: GNU General Public License, version 2, with the Classpath Exception. The full texts, and the notices for the third-party code inside OpenJDK, are the `legal/` directory of the bundled runtime, as jlink ships them.

### Electron and Chromium

Electron 44.9.3 at `Tinted.app/Contents/Frameworks`, with its licenses at `Tinted.app/Contents/Resources/LICENSE.electron.txt` and `LICENSES.chromium.html`.

- Source: https://github.com/electron/electron
- Electron is MIT licensed, Chromium is BSD licensed, and `LICENSES.chromium.html` lists the licenses of everything Chromium carries.

```
Copyright (c) Electron contributors
Copyright (c) 2013-2020 GitHub Inc.

Permission is hereby granted, free of charge, to any person obtaining
a copy of this software and associated documentation files (the
"Software"), to deal in the Software without restriction, including
without limitation the rights to use, copy, modify, merge, publish,
distribute, sublicense, and/or sell copies of the Software, and to
permit persons to whom the Software is furnished to do so, subject to
the following conditions:

The above copyright notice and this permission notice shall be
included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
```
