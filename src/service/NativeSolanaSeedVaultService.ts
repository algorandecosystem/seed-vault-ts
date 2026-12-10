import type { TurboModule } from "react-native";
import { TurboModuleRegistry } from "react-native";

export interface Spec extends TurboModule {
  isAvailable(): Promise<boolean>;
  hasUnauthorizedSeeds(): Promise<boolean>;
  getAuthorizedSeeds(): Promise<string>;
  authorizeSeed(): Promise<boolean>;
  signMessage(address: string, message: string): Promise<string | null>;
  signTransaction(address: string, transaction: string): Promise<string | null>;
}

export type SolanaSeedVaultServiceModule = Spec;

const NativeSolanaSeedVaultService: Spec | null =
  TurboModuleRegistry.get<Spec>("SolanaSeedVaultService");

export default NativeSolanaSeedVaultService;
