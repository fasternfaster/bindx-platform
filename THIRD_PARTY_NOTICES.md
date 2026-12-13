# Third-party notices

BindX's own code in this repository is licensed under the GNU General Public License, version 3. The full text is [LICENSE](LICENSE).

This file does not change that license. Third-party components keep their own licenses. Upstream `LICENSE` files inside vendored trees stay where they are. [NOTICE.txt](NOTICE.txt) is Qualcomm's notice. Leave that file as Qualcomm shipped it.

This is an inventory of what is in the tree on 7 October 2026. It is not a legal opinion.

## Qualcomm AI Engine Direct (QNN)

QAIRT 2.50.0.260828 `LICENSE.pdf` section 1 allows copying the SDK to develop an application, and distributing it only as object code incorporated in that application. It does not allow distributing the SDK on its own. The headers are source, so they stay off git. The runtime `.so` files may be inside the BindX APK. Local placement steps are in `bindx-service/src/main/cpp/qnn/README.md`.

`bindx-service/src/main/cpp/qnn/include/` is gitignored. `jniLibs/` is gitignored. [NOTICE.txt](NOTICE.txt) stays in the repo. The GPL does not cover the Qualcomm files.

BindX's own QNN glue is GPL-3 and lives in:

* `bindx-service/src/main/cpp/qnn/qnn_engine.cpp`
* `bindx-service/src/main/cpp/qnn/clip_tokenizer_fast.hpp`
* `bindx-service/src/main/cpp/qnn/ddim_scheduler.hpp`

`CMakeLists.txt` points `bindx_qnn` at `qnn/include` and stops if `QnnInterface.h` is missing.

LiteRT-LM does not compile against those headers. `LiteRtLlmEngine` loads `libQnn*.so` from the APK native-library directory through `Backend.NPU`. A `.litertlm` built by Qualcomm needs the runtime libraries from the same QAIRT version, not a newer copy of the headers.

`NOTICE.txt` also carries notices that arrived with the Qualcomm drop: SIL Open Font License fonts, LLVM with exceptions, RapidJSON (MIT), Eigen (MPL-2.0, with some LGPL-2.1 files), a Microsoft MIT notice, and the Unlicense. Those texts stay in `NOTICE.txt`. This audit did not find them as separate BindX compile targets.

## Components

| Component | Where it lives | License | Named in the old BindX license |
| :--- | :--- | :--- | :--- |
| stable-diffusion.cpp (vendored header only) | `bindx-service/src/main/cpp/qnn/clip_merges.hpp` | MIT. Copyright (c) 2023 leejet. The generated CLIP merges table the QNN tokenizer reads; the library itself was retired 2026-11-13 | Yes, inside `libbindx_qnn.so` |
| llama.cpp and ggml | `bindx-service/src/main/cpp/llama.cpp/LICENSE` | MIT. Copyright (c) 2023-2026 The ggml authors | Yes |
| whisper.cpp and ggml | `bindx-service/src/main/cpp/whisper.cpp/LICENSE` | MIT. Copyright (c) 2023-2024 The ggml authors | Yes |
| Piper | Not vendored. Voices are model files | Upstream Piper code is MIT. Voice files keep their own licenses | Yes, on the same line as ONNX Runtime |
| ONNX Runtime 1.28.0 | Maven `com.microsoft.onnxruntime:onnxruntime-android`. Also used by `bindx-open` | MIT. Copyright (c) Microsoft Corporation | Yes, on the Piper line |
| sherpa-onnx | `bindx-service/src/main/cpp/sherpa-onnx/include/c-api.h`. `libsherpa-onnx-c-api.so` is local and not in git | Apache-2.0 upstream (Xiaomi Corporation and the k2-fsa authors). Upstream LICENSE is stored beside the C header at `bindx-service/src/main/cpp/sherpa-onnx/LICENSE` | No |
| LiteRT-LM 0.12.0 | Maven `com.google.ai.edge.litertlm:litertlm-android` | Apache-2.0 | No |
| Vulkan-Hpp | `bindx-service/src/main/cpp/vulkan_include/` | Apache-2.0 OR MIT. Copyright 2015-2022 The Khronos Group Inc. | No |
| TensorFold (`libtensorfold_vulkan.so`) | `engine-tensorfold/src/main/jniLibs/arm64-v8a/libtensorfold_vulkan.so`, built by `scripts/build_tensorfold_android.ps1` from `ThinkOffApp/TensorFold` (`android-0.4.2`, fork of `ashhart/TensorFold`) | Apache-2.0 (engine). Optional Hexagon HMX prefill kernels (`libhmx_prefill_skel.so`) are MIT, adapted from `llama.cpp` `ggml-hexagon` | No |
| AndroidX, Kotlin, coroutines, OkHttp, Compose | Gradle version catalog | Apache-2.0 | No |
| EvalEx 3.8.0 | Maven `com.ezylang:EvalEx`, Spoke Chat calculator | Apache-2.0 | No |
| Mammoth 1.13.0 | Maven `org.zwobble.mammoth:mammoth`, Spoke Chat DOCX attachments | BSD-2-Clause | No |
| PdfBox-Android 2.0.27.0 | Maven `com.tom-roush:pdfbox-android`, Spoke Chat PDF attachments. BouncyCastle is not packaged | Apache-2.0 | No |
| Jsoup 1.17.2 | Maven `org.jsoup:jsoup`, Spoke Chat page and HTML extraction | MIT | No |
| Readability4J 1.0.8 | Maven `net.dankito.readability4j:readability4j`, Spoke Chat page and HTML extraction | Apache-2.0 | No |
| slf4j-api 1.7.25 | Maven `org.slf4j:slf4j-api`, pulled by Readability4J. No logger binding is packaged | MIT | No |
| quickjs4j 0.1.1 | Maven `io.roastedroot:quickjs4j`, Spoke Chat JavaScript sandbox | Apache-2.0. Embeds QuickJS (MIT) and runs it with Endive 1.1.0. Endive pulls Jackson | No |
| MicroPython WASI | `apps/spoke-chat/src/main/resources/sandbox/micropython-wasi.wasm` | MIT. Copyright (c) Damien P. George and the MicroPython contributors. The binary is the WASI artifact from `simonw/micropython-wasm` (MicroPython v1.27.0-preview). The notice sits beside the binary | No |
| Mermaid 12.3.0 | `apps/spoke-chat/src/main/assets/mermaid/mermaid.min.js` | MIT. Copyright (c) 2014 - 2022 Knut Sveidqvist. Self-contained classic bundle for Spoke Chat offline diagram rendering. Upstream notice sits beside the bundle in `LICENSE.txt` | No |
| Qualcomm QNN SDK | Local `qnn/include/` and `jniLibs/arm64-v8a/libQnn*.so`. Both gitignored. See `qnn/README.md` | Qualcomm proprietary. Object code may ship inside the APK. Headers stay off git | No |
| bindx-open | Sibling repository, Gradle `includeBuild("../bindx-open")` | Apache-2.0. The platform build does not relicense it | Yes, as the separate open-source SDK |

Nested third-party files inside llama.cpp and whisper.cpp keep the license files in those trees. That includes stb, nlohmann/json, cpp-httplib, miniaudio, utf8proc, and oniguruma. They are not copied into this table.

## Not shipped in the app

* `org.json:json` is `testImplementation` only. Its JSON license is not in the APK.
* JUnit, Espresso, MockK, and Turbine are test dependencies.

## Model weights

Files under `models/` are gitignored (`/models/`, `*.bin`, `*.gguf`, `*.safetensors`). They are not covered by the GPL. Each weight file keeps the license from its publisher.

## Gaps still open

* `NOTICE.txt` includes font, LLVM, RapidJSON, and Eigen notices that this audit could not tie to a BindX compile target. The file stays because it is Qualcomm's required notice.
* The Manager "Open Source Licenses & Attributions" dialog used to name only QNN and llama.cpp, and the llama.cpp line did not match the vendored LICENSE. That dialog now follows this inventory.
