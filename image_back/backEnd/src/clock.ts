export interface Clock {
  now(): number;
}

export const systemClock: Clock = {
  now: () => Date.now(),
};

/** A deliberately controllable clock used by scheduling/recovery tests. */
export class ManualClock implements Clock {
  constructor(private value: number = Date.now()) {}

  now(): number {
    return this.value;
  }

  advance(ms: number): number {
    this.value += ms;
    return this.value;
  }

  set(ms: number): void {
    this.value = ms;
  }
}
