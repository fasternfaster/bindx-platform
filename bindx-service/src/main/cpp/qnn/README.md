# Qualcomm AI Runtime SDK (local only)

BindX does not commit the Qualcomm SDK. The QAIRT 2.50 license lets you copy it onto a build machine and ship its libraries inside your own APK as object code. It does not let you publish the SDK on its own, and it does not let you commit the headers.

LiteRT-LM Gemma (`.litertlm`) does not compile against these headers. `LiteRtLlmEngine` calls `Backend.NPU(nativeLibraryDir)`, which loads `libQnn*.so` out of the APK. Those libraries have to be the same QAIRT version Qualcomm used to build that model. The headers below are what `qnn_engine.cpp` needs so this tree still compiles.

## Get the SDK

Download **Qualcomm AI Runtime SDK (Community)** for the version named on the model card:

https://softwarecenter.qualcomm.com/catalog/item/Qualcomm_AI_Runtime_Community

The 2.50.0.260828 zip unpacks to `qairt/2.50.0.260828/`. The license is `LICENSE.pdf` in that folder.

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
| `lib/aarch64-android/` | `libQnnSystem.so` |
| `lib/hexagon-v79/unsigned/` | `libQnnHtpV79Skel.so` |

`jniLibs/` is gitignored. The service packaging step puts those files into the APK. `Backend.NPU` and `qnn_engine.cpp` load them from the app native-library directory. Leave the older Hexagon skels out. The Gradle file already drops V68, V69, V73, V75, and V81.

A phone that already has matching libraries under `/vendor/lib64` can run without the APK copies. A Play build that has to run the Qualcomm `.litertlm` on the NPU needs the copies above inside the APK.
