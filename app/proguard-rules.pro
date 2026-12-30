# Keep libxposed entry point and hook package intact for reflective invocation.
-keep class io.github.z3taxd.palettewave.module.** { *; }

# Provided by LSPosed / Vector at runtime.
-dontwarn io.github.libxposed.api.**

# Keep Android manifest components.
-keep class io.github.z3taxd.palettewave.MainActivity { *; }
-keep class io.github.z3taxd.palettewave.SettingsProvider { *; }
