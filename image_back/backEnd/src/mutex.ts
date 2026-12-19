/**
 * In-process FIFO mutex keyed by a string. The backend is intentionally a
 * single Node process; this prevents concurrent chunk writes for one upload
 * and concurrent file replacement/re-verification for one media+target.
 */
export class KeyedMutex {
  private readonly tails = new Map<string, Promise<void>>();

  async run<T>(key: string, fn: () => Promise<T> | T): Promise<T> {
    const previous = this.tails.get(key) ?? Promise.resolve();
    let release!: () => void;
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    const tail = previous.then(() => gate);
    this.tails.set(key, tail);
    await previous;
    try {
      return await fn();
    } finally {
      release();
      if (this.tails.get(key) === tail) this.tails.delete(key);
    }
  }

  /** Acquires several keys in the caller's order and always releases all. */
  async withMany<T>(keys: string[], fn: () => Promise<T> | T): Promise<T> {
    const releases: Array<() => void> = [];
    try {
      for (const key of keys) {
        let release!: () => void;
        const previous = this.tails.get(key) ?? Promise.resolve();
        const gate = new Promise<void>((resolve) => {
          release = resolve;
        });
        const tail = previous.then(() => gate);
        this.tails.set(key, tail);
        await previous;
        releases.push(() => {
          release();
          if (this.tails.get(key) === tail) this.tails.delete(key);
        });
      }
      return await fn();
    } finally {
      for (let i = releases.length - 1; i >= 0; i--) releases[i]!();
    }
  }
}
