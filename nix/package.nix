{ lib, buildGoModule, version ? "dev" }:
buildGoModule {
  pname = "phone-router-agent";
  inherit version;
  src = ../agent;
  subPackages = [ "cmd/phone-router-agent" ];
  vendorHash = "sha256-N9+Fu1uNg4ORnb0wMY65uhExzGzv6Ap0pliSdzBbkqU=";
  env.CGO_ENABLED = 0;
  preCheck = ''
    export HOME=$(mktemp -d)
  '';
  ldflags = [
    "-s"
    "-w"
  ];
  meta = {
    description = "Go gadget agent and resolver helpers for phone-router";
    homepage = "https://github.com/MBanucu/phone-router";
    mainProgram = "phone-router-agent";
    platforms = lib.platforms.linux ++ lib.platforms.darwin;
  };
}
