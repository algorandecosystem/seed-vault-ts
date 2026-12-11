/**
 * Algorithm identifier used to route operations to the Seed Vault decorator
 * (see {@link import("./shim.ts").withSubtleSeedVault}).
 */
export const SEED_VAULT_ALGORITHM = "SeedVault";

/**
 * The name of this package, written to `metadata.owner` of every key record it
 * hydrates. A package only signs with, refreshes and removes the records it
 * owns, so keys written to the same store by another keystore are left alone.
 */
export const SEED_VAULT_OWNER = "@algorandecosystem/seed-vault";

/**
 * The `metadata.storage` value of a vault key: no material is held by any
 * storage driver, every private-key operation is delegated to the vault.
 */
export const SEED_VAULT_STORAGE = "external";

/** Android package of the Seed Vault service app (used for `<queries>` and install checks). */
export const SEED_VAULT_SERVICE_PACKAGE: string = "io.github.michaeltchuangllc.seedvault.service";

/**
 * Dangerous Android permission declared by the Seed Vault service. It must be
 * granted at runtime before seeds can be read or signed with.
 */
export const SEED_VAULT_PERMISSION: string = `${SEED_VAULT_SERVICE_PACKAGE}.ACCESS_SEED_VAULT`;
