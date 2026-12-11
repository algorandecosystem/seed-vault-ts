import { SeedVaultUnavailableError } from "../errors.ts";
import type { SeedVaultBatchSignRequest, SeedVaultBinding, SeedVaultKey } from "../types.ts";
import NativeSolanaSeedVaultService, {
  type SolanaSeedVaultServiceModule,
} from "./NativeSolanaSeedVaultService.ts";
import { decodeBase64, encodeBase64, invokeNative, toError } from "./utils.ts";

const BASE58_ALPHABET = "123456789ABCDEFGHJKLMNOPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";
const ED25519_PUBLIC_KEY_LENGTH = 32;

interface NativeAccount {
  id: string | number;
  address: string;
  name: string | null;
  derivationPath: string;
}

interface NativeSeed {
  authToken: string | number;
  name: string;
  accounts: NativeAccount[];
}

interface SolanaSeedVaultServiceBinding extends Omit<SeedVaultBinding, "signBatch"> {
  signBatch(request: SeedVaultBatchSignRequest): Promise<Uint8Array[] | null | undefined>;
  isAvailable(): Promise<boolean>;
  authorize(): Promise<boolean>;
  address(id: string): string | undefined;
}

function decodeBase58(value: string): Uint8Array {
  const bytes: number[] = [];
  for (const char of value) {
    let carry = BASE58_ALPHABET.indexOf(char);
    if (carry < 0) throw new TypeError(`Seed Vault returned an invalid Solana address: ${value}`);
    for (let index = 0; index < bytes.length; index++) {
      carry += (bytes[index] as number) * 58;
      bytes[index] = carry & 0xff;
      carry >>= 8;
    }
    while (carry > 0) {
      bytes.push(carry & 0xff);
      carry >>= 8;
    }
  }
  for (const char of value) {
    if (char !== "1") break;
    bytes.push(0);
  }
  const decoded = Uint8Array.from(bytes.reverse());
  if (decoded.length !== ED25519_PUBLIC_KEY_LENGTH) {
    throw new TypeError(`Seed Vault returned an invalid Solana address: ${value}`);
  }
  return decoded;
}

function decodeSeeds(json: string): NativeSeed[] {
  const value: unknown = JSON.parse(json);
  if (!Array.isArray(value)) throw new TypeError("Seed Vault returned an invalid seed list");
  return value as NativeSeed[];
}

/**
 * Creates a {@link SeedVaultBinding} for the Solana Mobile Seed Vault.
 * Keys are Ed25519 accounts identified as `<authToken>/<accountId>`; Solana
 * addresses (base58 public keys) are exposed through `address()`.
 */
export function createSolanaSeedVaultServiceBinding(options: {
  nativeModule?: SolanaSeedVaultServiceModule | null;
} = {}): SolanaSeedVaultServiceBinding {
  const nativeModule =
    options.nativeModule === undefined ? NativeSolanaSeedVaultService : options.nativeModule;
  const addresses = new Map<string, string>();

  const requireModule = (): SolanaSeedVaultServiceModule => {
    if (!nativeModule) throw new SeedVaultUnavailableError("native service module is not installed");
    return nativeModule;
  };

  const isAvailable = async (): Promise<boolean> => {
    if (!nativeModule) return false;
    try {
      return await nativeModule.isAvailable();
    } catch {
      return false;
    }
  };

  const requireAvailable = async (): Promise<SolanaSeedVaultServiceModule> => {
    const module = requireModule();
    if (!(await isAvailable())) {
      throw new SeedVaultUnavailableError("Solana Seed Vault is not available");
    }
    return module;
  };

  const requireAddress = (id: string): string => {
    const address = addresses.get(id);
    if (!address) throw new SeedVaultUnavailableError(`key is not in the authorized seed list: ${id}`);
    return address;
  };

  const listSeeds = async (module: SolanaSeedVaultServiceModule): Promise<NativeSeed[]> =>
    decodeSeeds(await invokeNative(() => module.getAuthorizedSeeds()));

  return {
    isAvailable,

    async authorize(): Promise<boolean> {
      const module = await requireAvailable();
      return invokeNative(() => module.authorizeSeed());
    },

    address(id: string): string | undefined {
      return addresses.get(id);
    },

    async keys(): Promise<SeedVaultKey[]> {
      const module = await requireAvailable();

      try {
        let seeds = await listSeeds(module);
        if (seeds.length === 0 && (await invokeNative(() => module.hasUnauthorizedSeeds()))) {
          if (await invokeNative(() => module.authorizeSeed())) seeds = await listSeeds(module);
        }
        addresses.clear();
        return seeds.flatMap((seed) =>
          seed.accounts.map((account) => {
            const id = `${seed.authToken}/${account.id}`;
            addresses.set(id, account.address);
            return {
              id,
              algorithm: "Ed25519",
              publicKey: decodeBase58(account.address),
              name: account.name ?? seed.name,
              metadata: {
                authToken: String(seed.authToken),
                accountId: String(account.id),
                derivationPath: account.derivationPath,
              },
            };
          }),
        );
      } catch (error) {
        if (error instanceof SeedVaultUnavailableError) throw error;
        throw new SeedVaultUnavailableError("could not list authorized seeds", toError(error));
      }
    },

    async sign(request) {
      const module = requireModule();
      const address = requireAddress(request.id);
      const encoded = encodeBase64(request.data);
      const signature = await invokeNative(() =>
        request.intent === "transaction"
          ? module.signTransaction(address, encoded)
          : module.signMessage(address, encoded),
      );
      return signature === null ? null : decodeBase64(signature);
    },

    async signBatch(request: SeedVaultBatchSignRequest): Promise<Uint8Array[] | null> {
      const module = requireModule();
      const address = requireAddress(request.id);
      if (request.data.length === 0) return [];
      const maxBatchSize = Math.max(1, await invokeNative(() => module.getMaxBatchSize()));
      const encoded = request.data.map(encodeBase64);
      const signatures: Uint8Array[] = [];
      for (let index = 0; index < encoded.length; index += maxBatchSize) {
        const chunk = encoded.slice(index, index + maxBatchSize);
        const json = await invokeNative(() =>
          request.intent === "transaction"
            ? module.signTransactions(address, chunk)
            : module.signMessages(address, chunk),
        );
        if (json === null) return null;
        const decoded: unknown = JSON.parse(json);
        if (!Array.isArray(decoded) || decoded.length !== chunk.length) {
          throw new TypeError("Seed Vault returned an unexpected number of signatures");
        }
        signatures.push(...decoded.map((signature) => decodeBase64(String(signature))));
      }
      return signatures;
    },
  };
}

export type { SolanaSeedVaultServiceBinding };
