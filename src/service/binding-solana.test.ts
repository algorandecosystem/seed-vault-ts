import { vi } from "vitest";

vi.mock("react-native", () => ({
  TurboModuleRegistry: {
    get: () => null,
  },
}));

import { describe, expect, it } from "vitest";

import { SeedVaultUnavailableError } from "../errors.ts";
import type { SolanaSeedVaultServiceModule } from "./NativeSolanaSeedVaultService.ts";
import { createSolanaSeedVaultServiceBinding } from "./binding-solana.ts";

const ADDRESS = "11111111111111111111111111111111";

const seed = {
  authToken: "7",
  name: "Primary",
  accounts: [{ id: "3", address: ADDRESS, name: null, derivationPath: "bip32:/m/44'/501'/0'" }],
};

function createNativeModule(
  overrides: Partial<SolanaSeedVaultServiceModule> = {},
): SolanaSeedVaultServiceModule {
  return {
    isAvailable: vi.fn().mockResolvedValue(true),
    hasUnauthorizedSeeds: vi.fn().mockResolvedValue(false),
    getAuthorizedSeeds: vi.fn().mockResolvedValue(JSON.stringify([seed])),
    authorizeSeed: vi.fn().mockResolvedValue(true),
    signMessage: vi.fn().mockResolvedValue("CQgH"),
    signTransaction: vi.fn().mockResolvedValue("CgsM"),
    getMaxBatchSize: vi.fn().mockResolvedValue(2),
    signTransactions: vi.fn(async (_address: string, payloads: string[]) =>
      JSON.stringify(payloads.map(() => "CgsM")),
    ),
    signMessages: vi.fn(async (_address: string, payloads: string[]) =>
      JSON.stringify(payloads.map(() => "CQgH")),
    ),
    ...overrides,
  } as SolanaSeedVaultServiceModule;
}

describe("Solana Seed Vault service binding", () => {
  it("maps accounts to Ed25519 keys and keeps addresses behind the binding", async () => {
    const binding = createSolanaSeedVaultServiceBinding({ nativeModule: createNativeModule() });

    const keys = await binding.keys();

    expect(keys).toHaveLength(1);
    expect(keys[0]).toMatchObject({ id: "7/3", algorithm: "Ed25519", name: "Primary" });
    expect(keys[0]?.publicKey).toEqual(new Uint8Array(32));
    expect(binding.address("7/3")).toBe(ADDRESS);
  });

  it("authorizes a seed when none is authorized yet", async () => {
    const getAuthorizedSeeds = vi
      .fn()
      .mockResolvedValueOnce("[]")
      .mockResolvedValueOnce(JSON.stringify([seed]));
    const nativeModule = createNativeModule({
      getAuthorizedSeeds,
      hasUnauthorizedSeeds: vi.fn().mockResolvedValue(true),
    });
    const binding = createSolanaSeedVaultServiceBinding({ nativeModule });

    expect(await binding.keys()).toHaveLength(1);
    expect(nativeModule.authorizeSeed).toHaveBeenCalledOnce();
  });

  it("routes transactions and messages to the matching native call", async () => {
    const nativeModule = createNativeModule();
    const binding = createSolanaSeedVaultServiceBinding({ nativeModule });
    await binding.keys();
    const data = new Uint8Array([1, 2, 3]);

    expect(await binding.sign({ id: "7/3", data, intent: "transaction" })).toEqual(
      new Uint8Array([10, 11, 12]),
    );
    expect(nativeModule.signTransaction).toHaveBeenCalledWith(ADDRESS, "AQID");

    expect(await binding.sign({ id: "7/3", data, intent: "bytes" })).toEqual(
      new Uint8Array([9, 8, 7]),
    );
    expect(nativeModule.signMessage).toHaveBeenCalledWith(ADDRESS, "AQID");
  });

  it("signs batches in chunks of the vault limit and routes by intent", async () => {
    const nativeModule = createNativeModule();
    const binding = createSolanaSeedVaultServiceBinding({ nativeModule });
    await binding.keys();
    const data = [new Uint8Array([1]), new Uint8Array([2]), new Uint8Array([3])];

    const signatures = await binding.signBatch({ id: "7/3", data, intent: "transaction" });

    expect(signatures).toEqual(Array.from({ length: 3 }, () => new Uint8Array([10, 11, 12])));
    expect(nativeModule.signTransactions).toHaveBeenNthCalledWith(1, ADDRESS, ["AQ==", "Ag=="]);
    expect(nativeModule.signTransactions).toHaveBeenNthCalledWith(2, ADDRESS, ["Aw=="]);

    await binding.signBatch({ id: "7/3", data: [data[0] as Uint8Array], intent: "bytes" });
    expect(nativeModule.signMessages).toHaveBeenCalledWith(ADDRESS, ["AQ=="]);
  });

  it("resolves null for a batch the user rejects", async () => {
    const binding = createSolanaSeedVaultServiceBinding({
      nativeModule: createNativeModule({ signTransactions: vi.fn().mockResolvedValue(null) }),
    });
    await binding.keys();

    expect(
      await binding.signBatch({ id: "7/3", data: [new Uint8Array([1])], intent: "transaction" }),
    ).toBeNull();
  });

  it("resolves null when the user rejects", async () => {
    const binding = createSolanaSeedVaultServiceBinding({
      nativeModule: createNativeModule({ signTransaction: vi.fn().mockResolvedValue(null) }),
    });
    await binding.keys();

    expect(
      await binding.sign({ id: "7/3", data: new Uint8Array([1]), intent: "transaction" }),
    ).toBeNull();
  });

  it("reports unavailability", async () => {
    const missing = createSolanaSeedVaultServiceBinding({ nativeModule: null });
    expect(await missing.isAvailable()).toBe(false);
    await expect(missing.keys()).rejects.toBeInstanceOf(SeedVaultUnavailableError);

    const notInstalled = createSolanaSeedVaultServiceBinding({
      nativeModule: createNativeModule({ isAvailable: vi.fn().mockResolvedValue(false) }),
    });
    await expect(notInstalled.keys()).rejects.toBeInstanceOf(SeedVaultUnavailableError);
  });

  it("rejects an invalid address", async () => {
    const bad = { ...seed, accounts: [{ ...seed.accounts[0], address: "0OIl" }] };
    const binding = createSolanaSeedVaultServiceBinding({
      nativeModule: createNativeModule({
        getAuthorizedSeeds: vi.fn().mockResolvedValue(JSON.stringify([bad])),
      }),
    });

    await expect(binding.keys()).rejects.toBeInstanceOf(SeedVaultUnavailableError);
  });
});
