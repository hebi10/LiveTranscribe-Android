export const MAX_PCM_BYTES = 6400;
export const PCM_BYTES_PER_MS = 32;
export const SESSION_MS = 30 * 60_000;
export const MAX_BUFFERED_BYTES = 64 * 1024;

export function upstreamRequest(task) {
  if (task === "translate") {
    return {
      url: "wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate",
      inputEvent: "session.input_audio_buffer.append",
    };
  }
  if (task === "transcribe") {
    return {
      url: "wss://api.openai.com/v1/realtime?intent=transcription",
      inputEvent: "input_audio_buffer.append",
    };
  }
  throw new Error("Invalid translation task");
}

export function sessionUpdate(task, language) {
  if (task === "translate") {
    return { type: "session.update", session: { audio: { output: { language: "ko" } } } };
  }
  const transcription = { model: "gpt-live-transcribe" };
  if (language !== "auto") transcription.language = language;
  return {
    type: "session.update",
    session: {
      type: "transcription",
      audio: {
        input: {
          format: { type: "audio/pcm", rate: 24000 },
          transcription,
          turn_detection: null,
        },
      },
    },
  };
}

export class PcmResampler {
  #inputTick = 0;
  #outputTick = 0;
  #previous = 0;

  push(pcm) {
    const result = Buffer.allocUnsafe(2 * Math.ceil(pcm.length * 0.75));
    let offset = 0;
    for (let index = 0; index < pcm.length; index += 2) {
      const current = pcm.readInt16LE(index);
      while (this.#outputTick <= this.#inputTick) {
        const distance = this.#inputTick - this.#outputTick;
        const value = Math.round(current + (this.#previous - current) * (distance / 3));
        result.writeInt16LE(value, offset);
        offset += 2;
        this.#outputTick += 2;
      }
      this.#previous = current;
      this.#inputTick += 3;
    }
    return result.subarray(0, offset);
  }

  finish() {
    const remaining = Math.max(0, Math.ceil((this.#inputTick - this.#outputTick) / 2));
    const tail = Buffer.alloc(remaining * 2);
    for (let offset = 0; offset < tail.length; offset += 2) tail.writeInt16LE(this.#previous, offset);
    this.#outputTick += remaining * 2;
    return tail;
  }
}
