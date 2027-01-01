# Third-party notices

Rivet is Apache-2.0 (see `LICENSE`). It also ships other people's work.
Each part keeps its own license. This file says what, whose, and under
what terms. License texts that must be reproduced word for word are
quoted as-is — everything else is kept short on purpose.

## The terminal toolchain

Rivet's built-in terminal ships three ported tools. We built them from
source for Android; the build recipes and our patches are in
[`toolchain/`](toolchain/) in this repo.

For builds that include the optional terminal command set, exact source URLs,
versions, checksums and unabridged upstream notices (including the selected Go
and Rust dependencies) are bundled in `terminal-tool-notices`. See the
[reproducible terminal toolchain recipe](toolchain/terminal-tools/README.md).
The source-only recipe does not itself add any third-party executable.

**BusyBox 1.36.1** — shell and core utilities.
Copyright the BusyBox contributors. License: GPL-2.0
(`licenses/GPL-2.0.txt`). Source: https://busybox.net/downloads/busybox-1.36.1.tar.bz2 —
our config is `toolchain/busybox.config`, recipe `toolchain/busybox-recipe.md`.

**Git 2.56.0** — the `git` command (binary + HTTPS remote helper).
Copyright the Git contributors. License: GPL-2.0
(`licenses/GPL-2.0.txt`). Source: https://mirrors.edge.kernel.org/pub/software/scm/git/git-2.56.0.tar.xz —
our patches are in `toolchain/git/patches/`, build script
`toolchain/git/build.sh`, recipe `toolchain/git/git-recipe.md`. Git links the system zlib (zlib license,
Copyright (C) 1995–2024 Jean-loup Gailly and Mark Adler).

**Libraries linked into Git**

**OpenSSL 3.3.2** uses Apache-2.0. The license text is in `LICENSE`.
Copyright (c) 1998–2024 The OpenSSL Project Authors.
Copyright (c) 1995–1998 Eric A. Young, Tim J. Hudson.

**libcurl 8.23.0 · curl License**

```text
COPYRIGHT AND PERMISSION NOTICE

Copyright (c) 1996 - 2026, Daniel Stenberg, <daniel@haxx.se>, and many
contributors, see the THANKS file.

All rights reserved.

Permission to use, copy, modify, and distribute this software for any purpose
with or without fee is hereby granted, provided that the above copyright
notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT OF THIRD PARTY RIGHTS. IN
NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE
OR OTHER DEALINGS IN THE SOFTWARE.

Except as contained in this notice, the name of a copyright holder shall not
be used in advertising or otherwise to promote the sale, use or other dealings
in this Software without prior written authorization of the copyright holder.
```

**Expat 2.10.0 · MIT**

```text
Copyright (c) 1998-2000 Thai Open Source Software Center Ltd and Clark Cooper
Copyright (c) 2001-2025 Expat maintainers

Permission is hereby granted, free of charge, to any person obtaining
a copy of this software and associated documentation files (the
"Software"), to deal in the Software without restriction, including
without limitation the rights to use, copy, modify, merge, publish,
distribute, sublicense, and/or sell copies of the Software, and to
permit persons to whom the Software is furnished to do so, subject to
the following conditions:

The above copyright notice and this permission notice shall be included
in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY
CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT,
TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE
SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
```

**PCRE2 10.49 · BSD-3-Clause with the PCRE2 exception**

```text
PCRE2 Licence
=============

| SPDX-License-Identifier: | BSD-3-Clause WITH PCRE2-exception |
|---------|-------|

PCRE2 is a library of functions to support regular expressions whose syntax
and semantics are as close as possible to those of the Perl 5 language.

Releases 10.00 and above of PCRE2 are distributed under the terms of the "BSD"
licence, as specified below, with one exemption for certain binary
redistributions. The documentation for PCRE2, supplied in the "doc" directory,
is distributed under the same terms as the software itself. The data in the
testdata directory is not copyrighted and is in the public domain.

The basic library functions are written in C and are freestanding. Also
included in the distribution is a just-in-time compiler that can be used to
optimize pattern matching. This is an optional feature that can be omitted when
the library is built. The just-in-time compiler is separately licensed under the
"2-clause BSD" licence.


COPYRIGHT
---------

### The basic library functions

    Written by:       Philip Hazel
    Email local part: Philip.Hazel
    Email domain:     gmail.com

    Retired from University of Cambridge Computing Service,
    Cambridge, England.

    Copyright (c) 1997-2007 University of Cambridge
    Copyright (c) 2007-2024 Philip Hazel
    All rights reserved.

### PCRE2 Just-In-Time compilation support

    Written by:       Zoltan Herczeg
    Email local part: hzmester
    Email domain:     freemail.hu

    Copyright (c) 2010-2024 Zoltan Herczeg
    All rights reserved.

### Stack-less Just-In-Time compiler

    Written by:       Zoltan Herczeg
    Email local part: hzmester
    Email domain:     freemail.hu

    Copyright (c) 2009-2024 Zoltan Herczeg
    All rights reserved.

The code in the `deps/sljit` directory has its own LICENSE file.

### All other contributions

Many other contributors have participated in the authorship of PCRE2. As PCRE2
has never required a Contributor Licensing Agreement, or other copyright
assignment agreement, all contributions have copyright retained by each
original contributor or their employer.


THE "BSD" LICENCE
-----------------

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notices,
  this list of conditions and the following disclaimer.

* Redistributions in binary form must reproduce the above copyright
  notices, this list of conditions and the following disclaimer in the
  documentation and/or other materials provided with the distribution.

* Neither the name of the University of Cambridge nor the names of any
  contributors may be used to endorse or promote products derived from this
  software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
POSSIBILITY OF SUCH DAMAGE.


EXEMPTION FOR BINARY LIBRARY-LIKE PACKAGES
------------------------------------------

The second condition in the BSD licence (covering binary redistributions) does
not apply all the way down a chain of software. If binary package A includes
PCRE2, it must respect the condition, but if package B is software that
includes package A, the condition is not imposed on package B unless it uses
PCRE2 independently.
```

**CPython 3.12.3** — the `python3` command, its standard library, and pip 24.0.
Copyright the Python Software Foundation. License: PSF License
(`licenses/PSF.txt`). Source: https://www.python.org/ftp/python/3.12.3/Python-3.12.3.tgz —
our patches are in `toolchain/python-patches/`, recipe
`toolchain/python-recipe.md`.

Python's extension modules statically include: **OpenSSL 3.x**
(Apache-2.0, Copyright The OpenSSL Project), **SQLite** (public domain),
**libffi** (MIT, Copyright (C) 1996–2023 Anthony Green and others),
**expat** (MIT, Copyright (C) 1998–2000 Thai Open Source Software Center
and Clark Cooper; (C) 2001–2022 the Expat maintainers), **zlib** (above),
**bzip2** (BSD-style, Copyright (C) 1996–2010 Julian R Seward), and
**liblzma** from XZ Utils (public domain). None of these change the PSF
terms above; their full texts ship with Python's own license file.

**Bundled Python packages.** The sandbox Python preinstalls these packages
from pinned wheels (`toolchain/python-packages.lock`); their license texts
ship inside `toolchain/src/main/assets/python-packages.zip` in each
`*.dist-info` directory, and libxml2/libxslt's notices are in
`licenses/libxml2-COPYING.txt` and `licenses/libxslt-COPYING.txt`.

- **pypdf 7.4.2** — BSD-3-Clause, Copyright pypdf contributors.
- **requests 2.34.2** — Apache-2.0, Copyright Kenneth Reitz and contributors
  (NOTICE included in its dist-info).
- **urllib3 2.8.1** — MIT, Copyright urllib3 contributors.
- **charset-normalizer 3.5.3** — MIT, Copyright Ahmed R. Tahar.
- **idna 3.22** — BSD-3-Clause, Copyright Kim Davies.
- **certifi 2026.11.20** — MPL-2.0, Copyright Kenneth Reitz and certifi contributors.
- **beautifulsoup4 4.15.0** — MIT, Copyright Leonard Richardson.
- **soupsieve 4.1.6** — MIT, Copyright Isaac Muse.
- **typing_extensions 4.16.0** — PSF-2.0, Copyright Python Software Foundation.
- **Markdown 3.11.5** — BSD-3-Clause, Copyright Waylan Limberg.
- **lxml 5.3.0** — BSD-3-Clause, Copyright Infrae and lxml contributors;
  Android arm64 wheel from the Chaquopy package repository.
- **libxml2 2.9.8** — MIT, Copyright Daniel Veillard (Chaquopy Android build).
- **libxslt / libexslt 1.1.32** — MIT, Copyright Daniel Veillard (Chaquopy Android build).

**GPL corresponding source.** Each Rivet release ships
`Rivet-toolchain-source.tar.gz` alongside the APK. It contains the complete
corresponding source for BusyBox and Git, including the upstream archives,
the sources of Git's statically linked dependencies, and the build scripts,
patches and configuration used for the shipped binaries.

## Terminal emulator (from Termux)

Rivet includes `terminal-emulator` source from
[`termux/termux-app`](https://github.com/termux/termux-app), pinned to
`084d709fbf23ea83b5cb85fd3d795c775be06676`. Upstream's `LICENSE.md`
makes this library an Apache-2.0 exception to the app's GPLv3 license.
The Apache-2.0 text is reproduced verbatim in Sections 1–9 of Rivet's `LICENSE` (ApacheNC-1.0); the Termux-derived library itself remains under Apache-2.0 as upstream granted it. Rivet keeps the
`com.termux.terminal` package name, and changed: Gradle packaging,
native error cleanup, `ParcelFileDescriptor` instead of reflective
file-descriptor access, and process-group cleanup. Changed files carry a
notice at the top. Rivet's `command.c` in the same library is original
code. Rivet is not part of Termux, and no other Termux code or binaries
are included.

`terminal-emulator/AndroidUtils.java` contains code from upstream
`termux-shared`, MIT-licensed at the pinned revision:

    Copyright (c) the Termux contributors.

    Permission is hereby granted, free of charge, to any person obtaining a copy
    of this software and associated documentation files (the "Software"), to deal
    in the Software without restriction, including without limitation the rights
    to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
    copies of the Software, and to permit persons to whom the Software is
    furnished to do so, subject to the following conditions:

    The above copyright notice and this permission notice shall be included in
    all copies or substantial portions of the Software.

    THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
    IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
    FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
    AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
    LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
    OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
    SOFTWARE.

`WcWidth.java` includes code and Unicode tables derived from
[`jquast/wcwidth`](https://github.com/jquast/wcwidth), revision
`1b9b6585b0080ea5cb88dc9815796505724793fe`, MIT:

    The MIT License (MIT)

    Copyright (c) 2014 Jeff Quast <contact@jeffquast.com>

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

    Markus Kuhn -- 2007-05-26 (Unicode 5.0)

    Permission to use, copy, modify, and distribute this software
    for any purpose and without fee is hereby granted. The author
    disclaims all warranties with regard to this software.

## Libraries

**jsoup 1.18.3** — HTML parsing. MIT.

```text
The MIT License

Copyright (c) 2009-2024 Jonathan Hedley <https://jsoup.org/>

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


**Shizuku API 13.1.5 (api and provider)** — optional shell-user commands through a
Shizuku UserService. The Shizuku app itself is separate and is not bundled.
Copyright (c) 2021 RikkaW. License: MIT. Used unmodified, as a library:

    MIT License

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

**AOSP apksig 8.9.2** — verifies update signatures.
Apache-2.0, copyright The Android Open Source Project. Used as the
published artifact, not copied or modified.

**Eclipse JGit core 6.10.1.202505221210-r** — local Git repository work
(checkpoints). Used unmodified, as a library. License: Eclipse
Distribution License 1.0:

    This program and the accompanying materials are made available
    under the terms of the Eclipse Distribution License v1.0 which
    accompanies this distribution, is reproduced below, and is
    available at http://www.eclipse.org/org/documents/edl-v10.php

    Copyright (c) 2007, EclipseSource and others.

    All rights reserved.

    Redistribution and use in source and binary forms, with or
    without modification, are permitted provided that the following
    conditions are met:

    - Redistributions of source code must retain the above copyright
      notice, this list of conditions and the following disclaimer.
    - Redistributions in binary form must reproduce the above
      copyright notice, this list of conditions and the following
      disclaimer in the documentation and/or other materials provided
      with the distribution.
    - Neither the name of the Eclipse Foundation, Inc. nor the
      names of its contributors may be used to endorse or promote
      products derived from this software without specific prior
      written permission.

    THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND
    CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES,
    INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
    MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
    ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
    CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
    SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT
    NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
    LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
    CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT,
    STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
    ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF
    ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

JGit's runtime dependencies: **JavaEWAH 1.2.3** (Apache-2.0),
**Apache Commons Codec 1.17.0** (Apache-2.0 — "Apache Commons Codec,
Copyright 2002-2024 The Apache Software Foundation; this product
includes software developed at The Apache Software Foundation
(https://www.apache.org/)"), and **SLF4J API 1.7.36** (MIT):

    Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland)
    All rights reserved.

    Permission is hereby granted, free  of charge, to any person obtaining
    a  copy  of this  software  and  associated  documentation files  (the
    "Software"), to  deal in  the Software without  restriction, including
    without limitation  the rights to  use, copy,  modify,  merge, publish,
    distribute,  sublicense, and/or sell  copies of  the Software,  and to
    permit persons to whom the Software  is furnished to do so, subject to
    the following conditions:

    The  above  copyright  notice  and  this permission  notice  shall  be
    included in all copies or substantial portions of the Software.

    THE  SOFTWARE IS  PROVIDED  "AS  IS", WITHOUT  WARRANTY  OF ANY  KIND,
    EXPRESS OR  IMPLIED, INCLUDING BUT NOT  LIMITED  TO  THE  WARRANTIES OF
    MERCHANTABILITY,    FITNESS    FOR    A   PARTICULAR    PURPOSE    AND
    NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
    LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
    OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
    WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## CA certificates

Rivet ships the curl.se Mozilla CA extract
(`https://curl.se/ca/cacert.pem`) as
`toolchain/src/main/assets/ca-certificates.pem`, so Python and Git trust
the same roots on every phone. The bundle is MPL-2.0; each root keeps
its own notice inside the PEM. Pinned hash and refresh steps:
`toolchain/CA-BUNDLE.md`.

## llama.cpp

Rivet embeds [llama.cpp](https://github.com/ggml-org/llama.cpp), pinned to
**v0.9.0** (commit `cd959bae99ff4bed22bef2604f45241c09bbb8c8`), built from source
for `arm64-v8a` as `librivet_llama.so`. Copyright (c) 2023-2026 the llama.cpp
contributors. License: MIT.

Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal in
the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
the Software, and to permit persons to whom the Software is furnished to do so,
subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## Model catalogue data

Rivet ships model IDs, token limits, input capabilities and USD token rates
from [models.dev](https://models.dev) under the [MIT license](licenses/models.dev-MIT.txt).
The offline snapshots are `model-limits.tsv` and `model-prices.tsv` in
`app/src/main/resources`. Their headers identify the sources and snapshot dates.

OpenRouter windows and rates come from [its model list](https://openrouter.ai/api/v1/models).
River publishes [deployment windows](https://docs.river.ai/guides/inference-models/) and
[a separate inference rate card](https://console.river.ai/api/public/pricing).
[Z.ai's price list](https://docs.z.ai/guides/overview/pricing) identifies its free chat models.
Sarvam publishes [chat model windows](https://docs.sarvam.ai/api/token-factory/models);
its rupee prices are not recorded as USD.

DeepSeek's [direct rates](https://api-docs.deepseek.com/quick_start/pricing/)
vary by UTC hour and Chinese public holidays. The [2026](https://english.beijing.gov.cn/workinginbeijing/laborrights/publicholidays/index.html)
and [2027](https://english.www.gov.cn/policies/latestreleases/202611/06/content_WS6aed74dcc6d00ca5f9a0e22e.html)
calendars cover weekday peak periods; no peak price is assumed for an unlisted year.

## Android startup code in the terminal download launcher

Rivet's `librivetfetch.so` is built from `toolchain/fetch/launcher.c`.
It includes Android Bionic startup code (`crtbegin_dynamic.o`) from
Android NDK r27c (27.2.12479018), under the following BSD terms:

```text
Copyright (C) 2012 The Android Open Source Project
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions
are met:
 * Redistributions of source code must retain the above copyright
   notice, this list of conditions and the following disclaimer.
 * Redistributions in binary form must reproduce the above copyright
   notice, this list of conditions and the following disclaimer in
   the documentation and/or other materials provided with the
   distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS
FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT,
INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING,
BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS
OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED
AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT
OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF
SUCH DAMAGE.
```
