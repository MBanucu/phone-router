{ lib, buildGoModule, version ? "dev" }:
buildGoModule {
  pname = "phone-router-agent";
  inherit version;
  src = ../agent;
  subPackages = [ "cmd/phone-router-agent" ];
  vendorHash = "sha256-1ckWAhiyEgGgIk/9Y/bgj4msc4eNVpsRgyIpxK8hDks=";
  env.CGO_ENABLED = 0;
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
