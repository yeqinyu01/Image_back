/**
 * Stable, filesystem-oriented identity for an album name.
 *
 * Album names that differ only by Unicode compatibility composition or case
 * are treated as the same logical album. Upper-then-lower folding also makes
 * common case-fold equivalents agree (for example Greek final sigma and ß).
 * The original validated spelling remains the display spelling; this key is
 * never used as a user-visible directory name.
 */
export function albumIdentityKey(name: string): string {
  return name.normalize('NFC').toUpperCase().normalize('NFC').toLowerCase().normalize('NFC');
}
