import { SeedVaultUnavailableError } from "../errors.ts";

const BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

export function encodeBase64(bytes: Uint8Array): string {
  let encoded = "";
  for (let index = 0; index < bytes.length; index += 3) {
    const first = bytes[index] as number;
    const second = bytes[index + 1];
    const third = bytes[index + 2];
    encoded += BASE64_ALPHABET[first >> 2];
    encoded += BASE64_ALPHABET[((first & 3) << 4) | ((second ?? 0) >> 4)];
    encoded += second === undefined ? "=" : BASE64_ALPHABET[((second & 15) << 2) | ((third ?? 0) >> 6)];
    encoded += third === undefined ? "=" : BASE64_ALPHABET[third & 63];
  }
  return encoded;
}

export function decodeBase64(encoded: string): Uint8Array {
  if (encoded.length % 4 !== 0 || !/^[A-Za-z0-9+/]*={0,2}$/.test(encoded)) {
    throw new TypeError("Seed Vault returned invalid base64 data");
  }

  const padding = encoded.endsWith("==") ? 2 : encoded.endsWith("=") ? 1 : 0;
  const bytes = new Uint8Array((encoded.length / 4) * 3 - padding);
  let outputIndex = 0;
  for (let index = 0; index < encoded.length; index += 4) {
    const first = BASE64_ALPHABET.indexOf(encoded[index] as string);
    const second = BASE64_ALPHABET.indexOf(encoded[index + 1] as string);
    const third = encoded[index + 2] === "=" ? 0 : BASE64_ALPHABET.indexOf(encoded[index + 2] as string);
    const fourth = encoded[index + 3] === "=" ? 0 : BASE64_ALPHABET.indexOf(encoded[index + 3] as string);
    bytes[outputIndex++] = (first << 2) | (second >> 4);
    if (outputIndex < bytes.length) bytes[outputIndex++] = ((second & 15) << 4) | (third >> 2);
    if (outputIndex < bytes.length) bytes[outputIndex++] = ((third & 3) << 6) | fourth;
  }
  return bytes;
}

export function toError(error: unknown): Error {
  return error instanceof Error ? error : new Error(String(error));
}

function isUnavailableRejection(error: unknown): boolean {
  return (
    typeof error === "object" &&
    error !== null &&
    "code" in error &&
    error.code === "E_SEED_VAULT_UNAVAILABLE"
  );
}

export async function invokeNative<T>(operation: () => Promise<T>): Promise<T> {
  try {
    return await operation();
  } catch (error) {
    if (isUnavailableRejection(error)) {
      throw new SeedVaultUnavailableError("Seed Vault service is not available", toError(error));
    }
    throw error;
  }
}

export function isSecurityRejection(error: unknown): boolean {
  return (
    typeof error === "object" &&
    error !== null &&
    (("code" in error && error.code === "E_SEED_VAULT_SECURITY") ||
      ("name" in error && error.name === "SecurityException"))
  );
}
