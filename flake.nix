{
  description = "phone-router Go gadget agent, resolver helpers and NixOS module";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs =
    { self, nixpkgs }:
    let
      systems = [
        "x86_64-linux"
        "aarch64-linux"
      ];
      forAllSystems =
        f:
        nixpkgs.lib.genAttrs systems (
          system: f nixpkgs.legacyPackages.${system}
        );
      version = self.shortRev or self.dirtyShortRev or "dev";
      mkPhoneRouterAgent = pkgs: pkgs.callPackage ./nix/package.nix { inherit version; };
    in
    {
      packages = forAllSystems (
        pkgs:
        let
          agent = mkPhoneRouterAgent pkgs;
        in
        {
          phone-router-agent = agent;
          default = agent;
        }
      );

      overlays.default = final: _prev: {
        phone-router-agent = mkPhoneRouterAgent final;
      };

      nixosModules = {
        phone-router-agent = ./nix/module.nix;
        default = self.nixosModules.phone-router-agent;
      };

      devShells = forAllSystems (pkgs: {
        default = pkgs.mkShell {
          packages = [ pkgs.go ];
        };
      });
    };
}
