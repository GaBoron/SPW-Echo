"""Streaming mono/stereo measurements. No tag inputs."""

import math

import numpy as np
import pyloudnorm
import soundfile as sf
from scipy.signal import find_peaks, sosfilt

MAX_SECONDS = 7200
MUSIC_SECONDS = 120
NOTES = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
# Krumhansl–Kessler major and minor pitch-class profiles.
PROFILES = [
    [6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88],
    [6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17],
]


def key_estimate(chroma):
    if np.count_nonzero(chroma > chroma.max() * 0.12) < 3:
        return None, None
    templates = [np.roll(p, i) for p in PROFILES for i in range(12)]
    scores = np.corrcoef([chroma, *templates])[0, 1:]
    second, best = scores.argsort()[-2:]
    score = float(scores[best])
    if not math.isfinite(score) or score < 0.65 or score - scores[second] < 0.05:
        return None, None
    return NOTES[best % 12] + (" major" if best < 12 else " minor"), round(score, 3)


def rhythm(envelope, hz):
    if len(envelope) < 6 * hz:
        return None, None, None
    smooth = np.convolve(envelope, np.ones(5) / 5, mode="valid")
    if np.std(smooth) <= 0.1 * np.mean(smooth):
        return None, None, 0.0
    flux = np.maximum(np.diff(envelope), 0)
    peaks, _ = find_peaks(
        flux, height=max(1e-5, 0.15 * flux.max(), 0.08 * max(envelope)), distance=round(0.08 * hz)
    )
    density = round(len(peaks) * hz / len(envelope), 3)
    if len(peaks) < 6:
        return None, None, density
    pulses = np.zeros_like(flux)
    pulses[peaks] = 1
    x = np.convolve(pulses, [1, 2, 3, 2, 1])
    x -= x.mean()
    lags = np.arange(round(hz * 60 / 200), round(hz) + 1)
    scores = [np.dot(x[k:], x[:-k]) / np.dot(x, x) for k in lags]
    best = max(scores)
    if best < 0.35:
        return None, None, density
    # Prefer the shortest near-equivalent period over integer multiples.
    index = next(
        i for i, s in enumerate(scores) if s >= 0.95 * best and s == max(scores[max(0, i - 1) : i + 2])
    )
    return round(float(60 * hz / lags[index]), 1), round(float(scores[index]), 3), density


def loudness(energies):
    if len(energies) < 4:
        return None
    blocks = np.convolve(energies, np.full(4, 0.25), mode="valid")
    audible = blocks[blocks >= 10 ** ((-70 + 0.691) / 10)]
    if not audible.size:
        return None
    gated = audible[audible >= audible.mean() * 0.1]
    return round(-0.691 + 10 * math.log10(gated.mean()), 2)


class SequentialAudio(sf.SoundFile):
    # SoundFile otherwise seeks after every read, losing MP3 bit reservoir
    # context and injecting periodic gaps at block boundaries.
    def seekable(self):
        return False


def measure(stream, checkpoint):
    with SequentialAudio(stream) as audio:
        rate, channels = audio.samplerate, audio.channels
        if (
            audio.format not in {"WAV", "WAVEX", "FLAC", "MP3", "OGG", "AIFF"}
            or channels > 2
            or not 8000 <= rate <= 192000
        ):
            return {"status": "unsupported"}
        if audio.frames > MAX_SECONDS * rate:
            return {"status": "too_long"}
        # Carry K-weighting state across 100 ms steps, including channel boundaries.
        meter = pyloudnorm.Meter(rate, filter_class="DeMan")
        sos = np.array([np.r_[f.b, f.a] for f in meter._filters.values()])
        state = np.zeros((len(sos), 2, channels))
        step, hop = round(rate / 10), round(rate / 100)
        energies, envelope = [], []
        chroma = np.zeros(12)
        freqs = np.fft.rfftfreq(rate, 1 / rate)
        band = (freqs >= 65) & (freqs <= 1500)
        pitch = np.rint(69 + 12 * np.log2(freqs[band] / 440)).astype(int) % 12
        window = np.hanning(rate)
        peak = power = count = 0
        tail = np.empty(0)
        for samples in audio.blocks(blocksize=rate, frames=audio.frames, always_2d=True):
            checkpoint()
            count += len(samples)
            if count > MAX_SECONDS * rate:
                return {"status": "too_long"}
            if not np.isfinite(samples).all():
                raise ValueError("invalid PCM")
            peak = max(peak, np.abs(samples).max())
            square = np.square(samples).mean(axis=1)
            power += square.sum()
            filtered, state = sosfilt(sos, samples, axis=0, zi=state)
            weighted = np.square(filtered).sum(axis=1)
            # Retain fractional steps at unusual sample rates.
            weighted = np.concatenate((tail, weighted))
            end = len(weighted) // step * step
            energies.extend(weighted[:end].reshape(-1, step).mean(axis=1))
            tail = weighted[end:]
            if count <= MUSIC_SECONDS * rate and len(samples) == rate:
                envelope.extend(np.sqrt(square[: rate // hop * hop].reshape(-1, hop).mean(axis=1)))
                spectrum = np.abs(np.fft.rfft(samples * window[:, None], axis=0))[band]
                chroma += np.bincount(pitch, weights=np.square(spectrum).sum(axis=1), minlength=12)
        if count != audio.frames or not count:
            return {"status": "decode_error"}
        bpm, periodicity, density = rhythm(envelope, rate // hop)
        key, correlation = key_estimate(chroma) if count >= 4 * rate else (None, None)
        return {
            "status": "ok" if peak else "silence",
            "sampleRateHz": rate,
            "channels": channels,
            "durationSeconds": round(count / rate, 3),
            "integratedLUFS": loudness(energies),
            "samplePeakDbFS": round(20 * math.log10(peak), 2) if peak else None,
            "crestFactorDb": round(10 * math.log10(peak**2 * count / power), 2) if peak else None,
            "bpm": bpm,
            "periodicity": periodicity,
            "onsetsPerSecond": density,
            "musicalKey": key,
            "keyCorrelation": correlation,
        }
