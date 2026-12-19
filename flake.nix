{
  description = "DocScan Lite — середовище збірки Android/Desktop (NixOS)";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      system = "x86_64-linux";
      pkgs = import nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };

      # AGP 8.13 за замовчуванням використовує build-tools 35.0.0
      buildToolsVersion = "35.0.0";

      androidComposition = pkgs.androidenv.composeAndroidPackages {
        platformVersions = [ "36" ];
        buildToolsVersions = [ buildToolsVersion ];
        includeEmulator = false;
        includeSystemImages = false;
        includeNDK = false;
      };

      androidSdk = androidComposition.androidsdk;
      sdkRoot = "${androidSdk}/libexec/android-sdk";
    in
    {
      devShells.${system}.default = pkgs.mkShell {
        packages = [
          pkgs.jdk21
          androidSdk # містить adb (platform-tools)
        ];

        JAVA_HOME = "${pkgs.jdk21}";
        ANDROID_HOME = sdkRoot;
        ANDROID_SDK_ROOT = sdkRoot;

        # aapt2, який Gradle тягне з Maven, не запускається на NixOS —
        # підставляємо версію з nixpkgs.
        GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdkRoot}/build-tools/${buildToolsVersion}/aapt2";
      };
    };
}
