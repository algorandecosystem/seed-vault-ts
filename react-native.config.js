export default {
  dependency: {
    platforms: {
      android: {
        sourceDir: "./android",
        packageImportPath: "import eco.algorand.seedvault.SeedVaultServicePackage;",
        packageInstance: "new SeedVaultServicePackage()",
      },
      ios: null,
    },
  },
};