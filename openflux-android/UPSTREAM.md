# Embedded OpenFluxAndroid

Android screens and connection service are from [OpenFluxAndroid](https://github.com/p1neappleXpress/OpenFluxAndroid/tree/9abef23), GPL-3.0. The shared UI is from [OpenFluxClientShared](https://github.com/p1neappleXpress/OpenFluxClientShared/tree/db9108fbbeed3b246082b911b9e45d28c986174a), GPL-3.0. The corresponding license texts are included in both modules.

The NekoBox drawer opens the upstream UI within the same APK on Android 8 and newer. Its activity and VPN run in a dedicated process, and its connection settings and profiles use their own storage. Android 5–7 retain the legacy NekoBox OpenFlux section. Compile the Go bindings with `bash buildScript/openflux/build-ui-core.sh` alongside the usual native build. The native bridge uses the same OpenFlux revision as the existing NekoBox bridge, with a separate JNI runtime name.
