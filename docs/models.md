# Language models: which file, how to get it, what it turns on

Vibeboard works without a language model, but it works best with one. The model is a small file that you download in your browser and import
into the keyboard; the app has no internet permission and cannot download anything itself. Everything below runs on the phone.

## What a model improves

- **Corrections that use the sentence.** The word decoder (which weighs where your thumb landed against the words that fit) asks the model how
  likely each candidate word is in this sentence, and decides with that. With a model the decoder corrects better than the standard
  autocorrect; without one it is not better, so the keyboard keeps the standard correction until a model is installed.
- **Key targets.** The key under your thumb is chosen with the model's expectation of the next letter as one of the inputs.
- **Next-word suggestions** after a space.

## Which file for which phone

The keyboard reads the phone's total and free memory, core count, 64-bit support and Android version and recommends a file (the function is
`ModelAdvisor` in `llm/`; its table is `ModelProfiles.files`, the catalog of known files). The classes are:

| Phone | Recommended file | Also |
|---|---|---|
| 64-bit, 6 GB or more of memory, 8 or more cores (the class the project measured) | `vibeboard-tt38m-v1-Q8_0.gguf` (39 MB) | SmolLM2-135M Q8_0 (138 MB) is optional: better next-word suggestions (about 1.5 points on the first suggestion), the same corrections, about three times the processor time |
| 64-bit, 3 GB or more, 4 or more cores | `vibeboard-tt38m-v1-Q8_0.gguf` | a larger model is unlikely to pay |
| 64-bit, 2 GB or more, otherwise | the lightest published file (today the same tt38m; a lighter project file would lead here) | the speed check below decides |
| not 64-bit, or under 2 GB of memory | no model: below the minimum, and the screen says why | the keyboard works as before |

Honest status: the project measured **one recent flagship phone and emulators**. The classes below the first row are judgments from measured
memory use and desktop timings, not tests on small phones. That is why the keyboard checks itself after the import (next section).

### The files

| File | Size | Needs (total memory) | Processor time per model call, relative | Where |
|---|---|---|---|---|
| `vibeboard-tt38m-v1-Q8_0.gguf` (the project's own, 37.9M parameters) | 40,862,656 bytes | 3 GB | 1.0 (measured on a flagship phone: about 48 ms) | the project's releases page: https://github.com/dhilanclaude/vibeboard/releases |
| SmolLM2-135M Q8_0 (Apache-2.0) | 144,810,560 bytes | 6 GB | about 3 (estimated from desktop timings) | https://huggingface.co/ggml-org/SmolLM2-135M-GGUF |
| a lighter project file (tt20m, 18.9M parameters) | 20,651,424 bytes | 2 GB | about 0.6 (estimated) | not published yet |
| distilgpt2 Q8_0, the stronger option (88M parameters; the upstream DistilGPT2 by Hugging Face, Apache-2.0, converted and quantized by the project) | 91,293,952 bytes | 4 GB | 1.6 (measured: about 79 ms per call) | the same releases page (model card: MODEL_CARD-distilgpt2.md) |

The stronger option: on phones with 64-bit, 6 GB or more of memory and 8 or more cores the setup shows distilgpt2 below the recommended file, with its own download and import buttons; it corrected slightly better in the developer's own testing and costs about 60 % more processor time per answer, so tt38m stays the default. On weaker phones it is listed only on the Language model screen under "other models", with the note that it may answer late. The larger models the project tried
(350M parameters) answered in time for fewer words and corrected no better on public text.
Each row is a catalog entry with its SHA-256 and size, so the keyboard recognizes the file on import. The catalog also knows other files
by identity so that their settings apply; only published entries with a page are ever recommended.

## Importing

1. The setup wizard asks for it as its second step: first enable the keyboard in the system settings, then the model (the recommended file, the download page, the import), then switch to the keyboard. "Continue without a model" skips it; without a model the keyboard chooses between words less well. Later, until a model is installed, there is a card at the top of the keyboard's settings ("Add a language model (recommended)"), and the Language model screen has the same steps.
2. "Open the download page" opens the page of the recommended file in your browser. Download the `.gguf` file.
3. "Import the downloaded file" opens the system file picker. Choose the file. The keyboard copies it into its private storage, computes its
   SHA-256 on a background thread, and says which of these it is: a known file (matches the published one), an unknown model file (valid
   GGUF, not in the catalog: it asks before using it), or a damaged one (wrong size for a known name, or cut short: download it again).
4. The model is not in the cloud backup, and not in a transfer before Android 12; a phone-to-phone transfer on Android 12 and up carries it, and the backup file carries it when you tick the box. Remove it on the same screen ("Delete model").

## What importing turns on, and how to take it back

When a model is installed, the keyboard turns on, once, the switches that need it and tells you on one screen:

| Switch | Where |
|---|---|
| Word decoder decides corrections | Settings > Text correction |
| Ask the language model about every word (already on by default today) | Settings > Text correction |
| Key targets use the language model (acts once Key targets is not off) | Settings > Typing accuracy |

The screen shows each switch; flipping one takes that one back, and "Undo all" takes back everything that was turned on just now. Rules:
a switch you have changed yourself is never touched; a switch that already has the wanted value is not written; after "Undo all" a later
import does not turn them on again; removing the model returns what the import turned on to its no-model behavior and keeps every value you
chose yourself. The list is one table in the code (`ModelDependents.TABLE`) so that changing what a model turns on is a one-place edit.

Without a model, the rows that need one are grayed and say so, and the word decoder's row says that it is not better than the standard correction
without a model.

## The speed check

The keyboard already records, for each word it asks the model about, whether the answer was there in time (by the commit plus the wait budget).
After the import it keeps a running count for the installed file. After at least **300 words** asked, if fewer than **85 %** of the answers
came in time, the Language model screen says so and suggests the lighter file (or switching off "Ask the language model about every word"); if the
model is fast enough it says nothing. Why 85 %: on the one phone the project measured, the models it recommends answered in time for 92 % to 99 %
of the words; the largest model it tried was projected at 85 % and judged too slow. Below 85 %, one answer in seven or more arrives too late to count.
The counts are kept in the app's own settings, per model file, and never leave the phone.

## About tt38m

A 37.9M-parameter Llama-style model with a 16,384-token vocabulary (the first 16,384 entries of the SmolLM2 tokenizer), trained from scratch by this
project for 500 million tokens, half of the loss distilled from SmolLM2-135M (Apache-2.0). Its training text includes sources whose terms are
not stated (Reddit comments, e-mail) and a share-alike source (Wikipedia); the model card published with the file lists every source with its terms
and the evaluation. On public held-out text its corrections are within noise of the 135M model's and its next-word suggestions are a little
worse (first suggestion 1.5 points lower), at about a third of the processor time and memory. English only; checked on one flagship phone and on emulators.

## License of the model files
`vibeboard-tt38m-v1-Q8_0.gguf` is released under the MIT License, copyright "Vibeboard contributors"; the tokenizer stored in it (the truncated SmolLM2-135M
tokenizer) stays under the Apache License 2.0, and its attribution, the teacher model and the training sources that ask for attribution ship with the file
(`ATTRIBUTION-model-tt38m.txt`, `LICENSE-model-tt38m.txt`). The model card lists every training source with its terms, including those with no stated license.
distilgpt2 and SmolLM2 are third-party files under the Apache License 2.0 (attribution in their model cards / on their pages).
