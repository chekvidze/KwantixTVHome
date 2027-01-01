# Сторонние компоненты

В Kwantix TV Home используются следующие сторонние библиотеки:

- AndroidX, Media3, Kotlin, kotlinx.coroutines, Okio, ZXing, dadb — Apache License 2.0.
- **kjmp2 1.1** — минималистичный декодер MPEG-1/2 Audio Layer II (MP2),
  Copyright (C) 2006–2013 Martin J. Fiedler <martin.fiedler@gmx.net>,
  лицензия zlib. В приложении используется порт на Kotlin
  (`app/src/main/java/ru/kwantix/home/Mp2Decoder.kt`), который является
  изменённой версией оригинала: глобальные буферы перенесены в поля класса,
  добавлены проверки границ и обёртка для Media3. Оригинал:
  https://github.com/technosaurus/PDMP2 (файлы `kjmp2.c`, `kjmp2.h`).

## kjmp2 — текст лицензии zlib

Copyright (C) 2006-2013 Martin J. Fiedler <martin.fiedler@gmx.net>

This software is provided 'as-is', without any express or implied
warranty. In no event will the authors be held liable for any damages
arising from the use of this software.

Permission is granted to anyone to use this software for any purpose,
including commercial applications, and to alter it and redistribute it
freely, subject to the following restrictions:

1. The origin of this software must not be misrepresented; you must not
   claim that you wrote the original software. If you use this software
   in a product, an acknowledgment in the product documentation would
   be appreciated but is not required.
2. Altered source versions must be plainly marked as such, and must not
   be misrepresented as being the original software.
3. This notice may not be removed or altered from any source
   distribution.
