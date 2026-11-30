# Qualcomm AI Runtime SDK (local only)

BindX does not commit the Qualcomm SDK. The QAIRT 2.52.1 license lets you copy it onto a build machine and ship its libraries inside your own APK as object code. It does not let you publish the SDK on its own, and it does not let you commit the headers.

LiteRT-LM Gemma (`.litertlm`) does not compile against these headers. `LiteRtLlmEngine` calls `Backend.NPU(nativeLibraryDir)`, which loads `libQnn*.so` out of the APK. Those libraries have to be the same QAIRT version Qualcomm used to build that model. The headers below are what `qnn_engine.cpp` needs so this tree still compiles.

## Get the SDK

Download **Qualcomm AI Runtime SDK (Community)** for the version named on the model card:

https://softwarecenter.qualcomm.com/catalog/item/Qualcomm_AI_Runtime_Community

The 2.52.1.261105 zip unpacks to `qairt/2.52.1.261105/`. The license is `LICENSE.pdf` in that folder.

## Headers (compile)

Copy the contents of `include/QNN/` to:

`bindx-service/src/main/cpp/qnn/include/`

`QnnInterface.h` must sit directly in that folder. This path is gitignored.

## Runtime libraries (APK)

Copy these into `bindx-service/src/main/jniLibs/arm64-v8a/`:

| From the SDK | File |
| :--- | :--- |
| `lib/aarch64-android/` | `libQnnHtp.so` |
| `lib/aarch64-android/` | `libQnnHtpPrepare.so` |
| `lib/aarch64-android/` | `libQnnHtpV73Stub.so` |
| `lib/aarch64-android/` | `libQnnHtpV75Stub.so` |
| `lib/aarch64-android/` | `libQnnHtpV79Stub.so` |
| `lib/aarch64-android/` | `libQnnHtpV81Stub.so` |
| `lib/aarch64-android/` | `libQnnHtpV85Stub.so` |
| `lib/aarch64-android/` | `libQnnSystem.so` |
| `lib/hexagon-v73/unsigned/` | `libQnnHtpV73Skel.so` |
| `lib/hexagon-v75/unsigned/` | `libQnnHtpV75Skel.so` |
| `lib/hexagon-v79/unsigned/` | `libQnnHtpV79Skel.so` |
| `lib/hexagon-v81/unsigned/` | `libQnnHtpV81Skel.so` |
| `lib/hexagon-v85/unsigned/` | `libQnnHtpV85Skel.so` |

`jniLibs/` is gitignored. The service packaging step puts those files into the APK. `Backend.NPU` and `qnn_engine.cpp` load them from the app native-library directory. Leave the older Hexagon skels (V68, V69) out. The Gradle file already drops them while keeping V73 (`SM8550`), V75 (`SM8650`), V79 (`SM8750`), V81 (`SM8850`), and V85 (`SM8975`).

A phone that already has matching libraries under `/vendor/lib64` can run without the APK copies. A Play build that has to run QNN / `.litertlm` models on the NPU needs the copies above inside the APK.
