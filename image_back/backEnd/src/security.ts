import {
  createHash,
  randomBytes,
  randomInt,
  randomUUID,
  scryptSync,
  timingSafeEqual,
} from 'node:crypto';

const SCRYPT_N = 16_384;
const SCRYPT_R = 8;
const SCRYPT_P = 1;
const SCRYPT_KEY_LENGTH = 64;
const SCRYPT_MAX_MEMORY = 64 * 1024 * 1024;

export function sha256Hex(data: string | Buffer): string {
  return createHash('sha256').update(data).digest('hex');
}

export function randomToken(bytes = 32): string {
  return randomBytes(bytes).toString('base64url');
}

export function randomId(): string {
  // UUIDv4 is URL-safe and the contract accepts any URL-safe string; no ID is
  // derived from a filename, hash or client-provided value.
  return randomUUID();
}

const SETUP_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

export function generateSetupCode(): string {
  const groups: string[] = [];
  for (let g = 0; g < 3; g++) {
    let group = '';
    for (let i = 0; i < 4; i++) group += SETUP_ALPHABET[randomInt(0, SETUP_ALPHABET.length)];
    groups.push(group);
  }
  return groups.join('-');
}

export function constantTimeStringEqual(a: string, b: string): boolean {
  const left = Buffer.from(a, 'utf8');
  const right = Buffer.from(b, 'utf8');
  if (left.length !== right.length) {
    // Still compare equal-length buffers so length is not the only timing
    // difference on the common path.
    const filler = Buffer.alloc(left.length);
    timingSafeEqual(left, filler);
    return false;
  }
  return timingSafeEqual(left, right);
}

export function constantTimeHexEqual(a: string, b: string): boolean {
  if (!/^[0-9a-f]+$/i.test(a) || !/^[0-9a-f]+$/i.test(b)) return false;
  const left = Buffer.from(a, 'hex');
  const right = Buffer.from(b, 'hex');
  if (left.length !== right.length) return false;
  return timingSafeEqual(left, right);
}

export function hashClientToken(token: string): string {
  return sha256Hex(token);
}

export interface PasswordRecord {
  algorithm: 'scrypt';
  n: number;
  r: number;
  p: number;
  salt: string;
  hash: string;
}

export function hashPassword(password: string): PasswordRecord {
  const salt = randomBytes(16);
  const hash = scryptSync(password, salt, SCRYPT_KEY_LENGTH, {
    N: SCRYPT_N,
    r: SCRYPT_R,
    p: SCRYPT_P,
    maxmem: SCRYPT_MAX_MEMORY,
  });
  return {
    algorithm: 'scrypt',
    n: SCRYPT_N,
    r: SCRYPT_R,
    p: SCRYPT_P,
    salt: salt.toString('base64'),
    hash: hash.toString('base64'),
  };
}

export function verifyPassword(password: string, record: PasswordRecord): boolean {
  try {
    if (record.algorithm !== 'scrypt') return false;
    const expected = Buffer.from(record.hash, 'base64');
    const actual = scryptSync(password, Buffer.from(record.salt, 'base64'), expected.length, {
      N: record.n,
      r: record.r,
      p: record.p,
      maxmem: SCRYPT_MAX_MEMORY,
    });
    return expected.length === actual.length && timingSafeEqual(expected, actual);
  } catch {
    return false;
  }
}

export function validateAdminPassword(password: unknown): password is string {
  return (
    typeof password === 'string' &&
    password.length >= 10 &&
    password.length <= 128 &&
    !/[\u0000-\u001f\u007f]/.test(password) &&
    password.trim().length === password.length
  );
}
