declare module 'heic-decode' {
  interface HeicDecodeInput {
    buffer: Uint8Array;
  }

  interface HeicDecodeResult {
    width: number;
    height: number;
    data: Uint8ClampedArray;
  }

  /** Decode the primary HEVC-compressed HEIF image using libheif-js/WASM. */
  export default function decode(input: HeicDecodeInput): Promise<HeicDecodeResult>;
}
