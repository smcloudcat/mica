Electron and Chromium notices

Electron (MIT) and Chromium (BSD-style and other third-party licenses) are separately distributed upstream components. Desktop builds embed a Windows x64 Electron/Chromium application runtime.

Upstream notices available from the unpacked runtime include `LICENSE`, `LICENSES.chromium.html`, and `version`. Use `licenses/` in the installed application directory for the notices shipped with a Mica release. Mica does not claim ownership of Electron, Chromium, Android System WebView, or upstream websites.

Included mihomo builds are produced by MetaCubeX/mihomo under GPL-3.0-or-later. They are downloaded using the exact GitHub release artifact SHA-256 and are generated offline/local release-build artifacts. The application repository source alone does NOT include or reproduce the mihomo source. When redistributing an installer containing mihomo, include the corresponding exact upstream source or an unaltered, readily available source offer, the applicable GPL text, copyright attribution, and notices. See https://github.com/MetaCubeX/mihomo .

React, React DOM, Vite, TypeScript, js-yaml, lucide-react, AndroidX WebKit, OkHttp, Gson, Electron Builder and transitive packages each retain their own published licenses. This file is an attribution index, not a replacement for upstream source notices. Validate the exact resolved dependency licenses and include their original notices in commercial/public release assets where required.

## qrcode.react 4.2.0

ISC License

Copyright (c) 2015, Paul O’Shannessy

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH
REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND
FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT,
INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM
LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR
OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR
PERFORMANCE OF THIS SOFTWARE.

This product bundles QR Code Generator, which is available under a
"MIT" license. For details, see src/third-party/qrcodegen.

## QR Code Generator (MIT)

Copyright (c) Project Nayuki.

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

## EasyList, EasyPrivacy and EasyList China

The bundled built-in ad-domain rules (`shared/rules/ad-domains.json`) are generated from the EasyList, EasyPrivacy and EasyList China filter lists, together with a small core list of advertising hosts maintained by Mica. The EasyList repository is dual licensed under GPL-3.0-or-later and CC BY-SA 3.0-or-later. Attribution: "The EasyList authors (https://easylist.to/)". Source lists: https://easylist.to/easylist/easylist.txt , https://easylist.to/easylist/easyprivacy.txt and https://easylist-downloads.adblockplus.org/easylistchina.txt . Only plain domain rules and pure third-party domain rules are extracted; path, wildcard, regular-expression, element-hiding and other option rules are not included. See https://easylist.to/pages/licence.html for licence details.
