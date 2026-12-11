import type { TurboModule } from "react-native";
import { TurboModuleRegistry } from "react-native";

export interface Spec extends TurboModule {
  isAvailable(): Promise<boolean>;
  hasUnauthorizedSeeds(): Promise<boolean>;
  getAuthorizedSeeds(): Promise<string>;
  authorizeSeed(): Promise<boolean>;
  signMessage(address: string, message: string): Promise<string | null>;
  signTransaction(address: string, transaction: string): Promise<string | null>;
  /** Most payloads the vault signs in one approval. */
  getMaxBatchSize(): Promise<number>;
  /** Signs base64 transactions under one approval; resolves a JSON array of base64 signatures. */
  signTransactions(address: string, transactions: string[]): Promise<string | null>;
  /** Signs base64 messages under one approval; resolves a JSON array of base64 signatures. */
  signMessages(address: string, messages: string[]): Promise<string | null>;
}

export type SolanaSeedVaultServiceModule = Spec;

const NativeSolanaSeedVaultService: Spec | null =
  TurboModuleRegistry.get<Spec>("SolanaSeedVaultService");

export default NativeSolanaSeedVaultService;
