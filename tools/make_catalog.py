import json, sys
# Catalog rule (user decision 2026-11-27, later raised the same day): on-device models are up to
# about 8B parameters. Models over 4B are optional extras, never part of the suggested pack.
MAX_PARAMS_B = 9.0

R = {  # repo -> pinned commit (Hugging Face API)
 "unsloth/Qwen3-1.7B-GGUF": "d7f544eead698dbd1f15126ef60b45a1e1933222",
 "Qwen/Qwen3-4B-GGUF": "bc640142c66e1fdd12af0bd68f40445458f3869b",
 "bartowski/Llama-3.2-3B-Instruct-GGUF": "5ab33fa94d1d04e903623ae72c95d1696f09f9e8",
 "ggml-org/gemma-3-4b-it-qat-GGUF": "bbcac0d065076c47042838c0675c602411b0dd4c",
 "unsloth/Phi-4-mini-instruct-GGUF": "78eb92a46fc37e6b524df991ed9aca9bc6aa7b80",
 "ggml-org/Qwen2.5-VL-3B-Instruct-GGUF": "5037fcf163dd95d1e41d1974465f0898ed108ca2",
 "ggerganov/whisper.cpp": "5359861c739e955e79d9a303bcbc70fb988958b1",
 "onnx-community/Kokoro-82M-v1.0-ONNX": "1939ad2a8e416c0acfeecc08a694d14ef25f2231",
 "rhasspy/piper-voices": "5ec43b186ef915a195d3ddbcfd9916e76c503c3f",
 "onnx-community/silero-vad": "e71cae966052b992a7eca6b17738916ce0eca4ec",
 "ggml-org/embeddinggemma-300M-GGUF": "0f741b5a6585bd53aeb15cd1372c56f2a0f65e12",
 "CompendiumLabs/bge-small-en-v1.5-gguf": "d32f8c040ea3b516330eeb75b72bcc2d3a780ab7",
 "ggml-org/functiongemma-270m-it-GGUF": "2566ce14aedfc14fdd0de955ba67346425e67126",
 "unsloth/Qwen3.5-0.8B-GGUF": "6ab461498e2023f6e3c1baea90a8f0fe38ab64d0",
 "unsloth/Qwen3.5-2B-GGUF": "f6d5376be1edb4d416d56da11e5397a961aca8ae",
 "unsloth/Qwen3.5-4B-GGUF": "e87f176479d0855a907a41277aca2f8ee7a09523",
 "mistralai/Ministral-3-3B-Instruct-2512-GGUF": "eb599d408350ea2bb60452cb86be7c7b2fc28227",
 "mistralai/Ministral-3-3B-Reasoning-2512-GGUF": "b432f0a2c144af8a1937b06e2ea7f75ebb4d0b31",
 "unsloth/Phi-4-mini-reasoning-GGUF": "6b9cfad9419cad66996ad42ebddbff9b34446479",
 "ggml-org/gemma-4-E2B-it-GGUF": "2a8538c2e2d4687953a86c422c7c623cfd022880",
 "nvidia/NVIDIA-Nemotron-3-Nano-4B-GGUF": "ba223d14e45525f7fae81db77ea8cabeb2fc6c25",
 "ibm-granite/granite-4.0-h-tiny-GGUF": "240a43d5efe7bdcfa4205b0019bb95e4cc6e5315",
 "LiquidAI/LFM2.5-8B-A1B-GGUF": "49c14831707011e64d70b2ebd8462ba08d608434",
 # Google SigLIP base (Apache-2.0), int8 ONNX export by Xenova.
 "Xenova/siglip-base-patch16-224": "4649052661e53c7000355844105f8a1792088239",
 # Jeveration image generation (Apache-2.0, arXiv 2611.24738): the backbone with the LoRA merged as GGUF (Meshwa),
 # the head / CLIP text / decoder as ONNX (linoyts). Both converted from linlinlinlinsdada/Jeveration@48c66dc.
 "Meshwa/Jeveration-GGUF": "d1dc311e14c59ea7cb520d8aa4d8849c17c0ec99",
 "linoyts/Jeveration-int8-ONNX": "687b4fe9993ade3525b54056708406152333bd27",
}

def f(repo, path, size, sha, name=None):
    return {"name": name or path.split("/")[-1],
            "url": f"https://huggingface.co/{repo}/resolve/{R[repo]}/{path}",
            "sizeBytes": size, "sha256": sha}

L = {"apache": ("Apache 2.0", "https://www.apache.org/licenses/LICENSE-2.0"),
     "mit": ("MIT", "https://opensource.org/license/mit"),
     "gemma": ("Gemma Terms of Use", "https://ai.google.dev/gemma/terms"),
     "llama": ("Llama 3.2 Community License", "https://www.llama.com/llama3_2/license/"),
     "nemotron": ("NVIDIA Nemotron Open Model License",
                  "https://www.nvidia.com/en-us/agreements/enterprise-software/nvidia-nemotron-open-model-license/"),
     "lfm": ("LFM Open License v1.0", "https://huggingface.co/LiquidAI/LFM2.5-8B-A1B/blob/main/LICENSE")}

def m(id, name, cat, quant, minram, lic, desc, files, params, runtime="llama.cpp", phase=None,
      suggested=False, requires=None, family=None):
    assert params <= MAX_PARAMS_B, f"{id}: {params}B is over the {MAX_PARAMS_B}B limit"
    d = {"id": id, "name": name, "category": cat, "quant": quant, "minRamGb": minram, "runtime": runtime,
         "paramsB": params, "license": L[lic][0], "licenseUrl": L[lic][1],
         "licenseNeedsAcceptance": lic in ("gemma", "llama", "nemotron", "lfm"),
         "description": desc, "suggested": suggested, "files": files}
    if phase: d["usableFromPhase"] = phase
    if requires: d["requires"] = requires
    if family: d["family"] = family
    return d

models = [
 # ---- Chat (usable now) ----
 m("qwen3.5-4b", "Qwen3.5 4B", "CHAT", "Q4_K_M", 12, "apache", "Default assistant and agent model. Best tool calling at this size.",
   [f("unsloth/Qwen3.5-4B-GGUF", "Qwen3.5-4B-Q4_K_M.gguf", 2740937888, "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4")],
   4.0, suggested=True, family="qwen35"),
 m("qwen3.5-2b", "Qwen3.5 2B", "CHAT", "Q4_K_M", 8, "apache", "Fast everyday chat. Runs cool.",
   [f("unsloth/Qwen3.5-2B-GGUF", "Qwen3.5-2B-Q4_K_M.gguf", 1280835840, "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223")],
   2.0, family="qwen35"),
 m("qwen3.5-0.8b", "Qwen3.5 0.8B", "CHAT", "Q8_0", 6, "apache", "Tiny and very fast. Quick commands and routing.",
   [f("unsloth/Qwen3.5-0.8B-GGUF", "Qwen3.5-0.8B-Q8_0.gguf", 811843840, "0ad885ffd4bb022fc4f0d33a3308fa108ef8613159d3b3a67e23abca056b7a6c")],
   0.8, family="qwen35"),
 m("gemma4-e2b", "Gemma 4 E2B", "CHAT", "Q4_0", 12, "apache", "Google's newest small model (2B effective parameters).",
   [f("ggml-org/gemma-4-E2B-it-GGUF", "gemma-4-E2B-it-Q4_0.gguf", 2841481184, "8e30dff3ac4c8434c49a7036fa15564bdbb6044e42bf04550bf1a096ad7e6a52")],
   2.0),
 m("ministral3-3b", "Ministral 3 3B", "CHAT", "Q4_K_M", 12, "apache", "Mistral's small model. Good writing, multilingual.",
   [f("mistralai/Ministral-3-3B-Instruct-2512-GGUF", "Ministral-3-3B-Instruct-2512-Q4_K_M.gguf", 2147023008, "9ed150d4367e68df0ac8e1540f6ddc65b42d0ee26378329d1ecbca60f93fc5f8")],
   3.0, family="mistral"),
 m("ministral3-3b-reasoning", "Ministral 3 3B Reasoning", "CHAT", "Q4_K_M", 12, "apache", "Thinks step by step before answering. Slower.",
   [f("mistralai/Ministral-3-3B-Reasoning-2512-GGUF", "Ministral-3-3B-Reasoning-2512-Q4_K_M.gguf", 2147021472, "7e9516cc01a039bb3e2d41227cdf388849bc1c942c4624c84567b1684cd9c0fc")],
   3.0, family="mistral"),
 m("phi4-mini", "Phi-4-mini 3.8B", "CHAT", "Q4_K_M", 12, "mit", "Follows instructions and structured output well.",
   [f("unsloth/Phi-4-mini-instruct-GGUF", "Phi-4-mini-instruct-Q4_K_M.gguf", 2491874272, "88c00229914083cd112853aab84ed51b87bdf6b9ce42f532d8c85c7c63b1730a")],
   3.8),
 m("phi4-mini-reasoning", "Phi-4-mini-reasoning 3.8B", "CHAT", "Q4_K_M", 12, "mit", "Maths and logic, thinks step by step. Slower.",
   [f("unsloth/Phi-4-mini-reasoning-GGUF", "Phi-4-mini-reasoning-Q4_K_M.gguf", 2491875232, "81878401a2f8160473649af89560a7fc0932f3623e4f6e58143d5dcbf71d6480")],
   3.8),
 m("qwen3-4b", "Qwen3 4B", "CHAT", "Q4_K_M", 12, "apache", "Previous Qwen generation. Strong tool calling.",
   [f("Qwen/Qwen3-4B-GGUF", "Qwen3-4B-Q4_K_M.gguf", 2497280256, "7485fe6f11af29433bc51cab58009521f205840f5b4ae3a32fa7f92e8534fdf5")],
   4.0, family="qwen3"),
 m("qwen3-1.7b", "Qwen3 1.7B", "CHAT", "Q4_K_M", 8, "apache", "Previous Qwen generation, small and fast.",
   [f("unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_K_M.gguf", 1107409472, "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897")],
   1.7, family="qwen3"),
 m("gemma3-4b", "Gemma 3 4B", "CHAT", "QAT Q4_0", 12, "gemma", "Previous Gemma generation. Good all-rounder.",
   [f("ggml-org/gemma-3-4b-it-qat-GGUF", "gemma-3-4b-it-qat-Q4_0.gguf", 2526080992, "ee91c3e7a4ab95d8c95672f9fcb58bf236b257e9f217966bcf53a5a6df4ab49a")],
   4.0),
 m("llama3.2-3b", "Llama 3.2 3B", "CHAT", "Q4_K_M", 12, "llama", "Light general chat.",
   [f("bartowski/Llama-3.2-3B-Instruct-GGUF", "Llama-3.2-3B-Instruct-Q4_K_M.gguf", 2019377696, "6c1a2b41161032677be168d354123594c0e6e67d2b9227c84f296ad037c728ff")],
   3.2),
 m("nemotron3-nano-4b", "Nemotron 3 Nano 4B", "CHAT", "Q4_K_M", 12, "nemotron",
   "NVIDIA's small hybrid (Mamba) model, built for assistants and tools. Can think step by step.",
   [f("nvidia/NVIDIA-Nemotron-3-Nano-4B-GGUF", "NVIDIA-Nemotron3-Nano-4B-Q4_K_M.gguf", 2837072864, "be5d9a656a51922f24f1f09a759cebb694e1f5d9728bf0ef9f8c972c5a0b5ef2")],
   4.0, family="nemotron3"),
 # ---- Large but fast: mixture-of-experts, only about 1B parameters work per word ----
 m("granite4-h-tiny", "Granite 4.0 H Tiny (7B)", "CHAT", "Q4_K_M", 12, "apache",
   "Large: 7B, but only about 1B works per word, so it stays fast. IBM. Good at tools and documents; plain writing.",
   [f("ibm-granite/granite-4.0-h-tiny-GGUF", "granite-4.0-h-tiny-Q4_K_M.gguf", 4230976352, "5a38b08c441ae1adbafb1d2b8a7167e0d48734d83af68b268cefea1eec553dcd")],
   6.9, family="granite4"),
 m("lfm2.5-8b-a1b", "LFM2.5 8B-A1B", "CHAT", "Q4_K_M", 16, "lfm",
   "Large: 8.3B, but only 1.5B works per word, so it stays fast. Liquid AI, built for phones. Strong at tools.",
   [f("LiquidAI/LFM2.5-8B-A1B-GGUF", "LFM2.5-8B-A1B-Q4_K_M.gguf", 5155564768, "4923ec14f06b968b74d663e5949867d2d9c3bf13a20b8be1a9f9af39989b2bb0")],
   8.3, family="lfm2"),
 # ---- Vision (runtime arrives in Phase 6) ----
 m("qwen3.5-4b-vision", "Qwen3.5 4B vision projector", "VISION", "F16", 12, "apache", "Lets Qwen3.5 4B read photos, screenshots and text in images.",
   [f("unsloth/Qwen3.5-4B-GGUF", "mmproj-F16.gguf", 672423616, "cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864", name="qwen3.5-4b-mmproj-F16.gguf")],
   0.3, suggested=True, requires="qwen3.5-4b"),
 m("gemma3-4b-vision", "Gemma 3 4B vision projector", "VISION", "F16", 12, "gemma", "Lets Gemma 3 4B read photos and screenshots.",
   [f("ggml-org/gemma-3-4b-it-qat-GGUF", "mmproj-model-f16-4B.gguf", 851251744, "c5271cab492e27cd123f808e9115a677b2ecfdb21c8152c1ad45cc455f3b592b")],
   0.4, requires="gemma3-4b"),
 m("qwen2.5-vl-3b", "Qwen2.5-VL 3B", "VISION", "Q4_K_M", 12, "apache", "Better at documents and dense screens.",
   [f("ggml-org/Qwen2.5-VL-3B-Instruct-GGUF", "Qwen2.5-VL-3B-Instruct-Q4_K_M.gguf", 1929901056, "d02fe9b69ad8cadbbd228e387667af66612c44bed29ffc8eb1e7caf9ac486c12"),
    f("ggml-org/Qwen2.5-VL-3B-Instruct-GGUF", "mmproj-Qwen2.5-VL-3B-Instruct-Q8_0.gguf", 844757728, "980c9b2f78c04e6cff93d277ada09e768394f112d75db3b4e9dea8a69f9fb904")],
   3.0, phase=6),
 # ---- Speech to text (Phase 5) ----
 m("whisper-base-en", "Whisper base.en", "STT", "whisper.cpp", 6, "mit", "Fastest. Good for short commands.",
   [f("ggerganov/whisper.cpp", "ggml-base.en.bin", 147964211, "a03779c86df3323075f5e796cb2ce5029f00ec8869eee3fdfb897afe36c6d002")],
   0.07, runtime="whisper.cpp"),
 m("whisper-small-en", "Whisper small.en", "STT", "whisper.cpp", 6, "mit", "Default speech recognition (English).",
   [f("ggerganov/whisper.cpp", "ggml-small.en.bin", 487614201, "c6138d6d58ecc8322097e0f987c32f1be8bb0a18532a3f88f734d1bbf9c41e5d")],
   0.24, runtime="whisper.cpp", suggested=True),
 m("whisper-large-v3-turbo", "Whisper large-v3-turbo", "STT", "q5_0", 8, "mit", "Most accurate. Also handles other languages.",
   [f("ggerganov/whisper.cpp", "ggml-large-v3-turbo-q5_0.bin", 574041195, "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2")],
   0.8, runtime="whisper.cpp"),
 # ---- Voices (Phase 5) ----
 m("kokoro-82m", "Kokoro 82M", "TTS", "ONNX int8", 6, "apache", "Not used: its pronunciation step needs GPL code (espeak-ng). For better voices, install a text-to-speech app and pick its voices in the bot editor.",
   [f("onnx-community/Kokoro-82M-v1.0-ONNX", "onnx/model_quantized.onnx", 92361116, "fbae9257e1e05ffc727e951ef9b9c98418e6d79f1c9b6b13bd59f5c9028a1478"),
    f("onnx-community/Kokoro-82M-v1.0-ONNX", "voices/af_heart.bin", 522240, "d583ccff3cdca2f7fae535cb998ac07e9fcb90f09737b9a41fa2734ec44a8f0b"),
    f("onnx-community/Kokoro-82M-v1.0-ONNX", "voices/am_michael.bin", 522240, "1d1f21dd8da39c30705cd4c75d039d265e9bc4a2a93ed09bc9e1b1225eb95ba1"),
    f("onnx-community/Kokoro-82M-v1.0-ONNX", "tokenizer.json", 3497, None)],
   0.08, runtime="onnx", phase=99),
 m("piper-lessac", "Piper voice (Lessac)", "TTS", "ONNX", 6, "mit", "Light voice. Waiting for a pronunciation library (espeak-ng).",
   [f("rhasspy/piper-voices", "en/en_US/lessac/medium/en_US-lessac-medium.onnx", 63201294, "5efe09e69902187827af646e1a6e9d269dee769f9877d17b16b1b46eeaaf019f"),
    f("rhasspy/piper-voices", "en/en_US/lessac/medium/en_US-lessac-medium.onnx.json", 4885, None)],
   0.02, runtime="onnx", phase=99),
 # ---- Memory (Phase 2) ----
 m("embeddinggemma-300m", "EmbeddingGemma 300M", "EMBEDDING", "Q8_0", 6, "gemma", "Memory and knowledge search.",
   [f("ggml-org/embeddinggemma-300M-GGUF", "embeddinggemma-300M-Q8_0.gguf", 333590944, "b5ce9d77a3fc4b3b39ccb5643c36777911cc4eb46a66962eadfa3f5f60490d63")],
   0.3, suggested=True),
 m("bge-small-en", "bge-small-en v1.5", "EMBEDDING", "Q8_0", 6, "mit", "Lighter, English only.",
   [f("CompendiumLabs/bge-small-en-v1.5-gguf", "bge-small-en-v1.5-q8_0.gguf", 36806944, "ec38e8da142596baa913124ae50550de284b6916bf59577ef2f0cb9660c2f514")],
   0.03),
 # ---- Helpers ----
 m("silero-vad", "Silero VAD", "UTILITY", "ONNX", 6, "mit", "Detects when you start and stop talking.",
   [f("onnx-community/silero-vad", "onnx/model.onnx", 2243022, "a4a068cd6cf1ea8355b84327595838ca748ec29a25bc91fc82e6c299ccdc5808", name="silero_vad.onnx")],
   0.002, runtime="onnx", suggested=True),
 m("functiongemma-270m", "FunctionGemma 270M", "UTILITY", "Q8_0", 6, "gemma", "Instant mapping of simple commands to tools.",
   [f("ggml-org/functiongemma-270m-it-GGUF", "functiongemma-270m-it-q8_0.gguf", 291557792, "83940d4dd9676710856f43523bed096164a595a96f6b34771610a03937de5270")],
   0.27, phase=2),
 m("siglip-base", "SigLIP base (photo search)", "UTILITY", "ONNX int8", 6, "apache",
   "Finds photos by description or by an example photo. Google SigLIP, converted by Xenova.",
   [f("Xenova/siglip-base-patch16-224", "onnx/vision_model_quantized.onnx", 99499129, "ef14a954f3d57e1806666432bd9785004c1dc27100aa260eee0cb0f10a5de058"),
    f("Xenova/siglip-base-patch16-224", "onnx/text_model_quantized.onnx", 111475220, "ad0329b1f35acc66d8953ff2559ce358da8eb0a7011794cf951523d63a4dbce2"),
    f("Xenova/siglip-base-patch16-224", "tokenizer.json", 2398744, "4a17c975210be5ab4c36b47d8dae4eefb866dbfb1e676e394aad85dc30a3ae08")],
   0.2, runtime="onnx", suggested=True),
 # ---- Images ----
 # Jeveration: 4B backbone + ~1.2B head/decoder/CLIP text = 5.2B in the paper's count. The 4B on-device rule has an
 # exception for it (user decision 2026-12-01); like every model over 4B it is never in the suggested pack.
 m("jeveration", "Jeveration (image generation)", "IMAGE", "Q4_K_M + ONNX fp16", 12, "apache",
   "Draws a 512 × 512 picture from an English description in one pass, on the phone.",
   [f("Meshwa/Jeveration-GGUF", "jeveration-backbone-Q4_K_M.gguf", 2741241920, "c7bb6964f3aeb13bcea59f8716a18320cb420a96ddc8b970f41bf11c0da79b84"),
    f("linoyts/Jeveration-int8-ONNX", "decision_embed_fp16.onnx", 5952, "d2917cb0ef7b4fecb5df1b90afcba391a1cf58e0588cbb073deab5b146a25760"),
    f("linoyts/Jeveration-int8-ONNX", "decision_embed_fp16.onnx_data", 29839360, "2d7c22cffb99429efd28ff7ef965eac906bd2e1e1012e9196294a6349025f853"),
    f("linoyts/Jeveration-int8-ONNX", "head_fp16.onnx", 313056, "de5c6edd29039e4a2bedd2d33514ac03d3b068e8e5589668e171d3aeb42bd6c0"),
    f("linoyts/Jeveration-int8-ONNX", "head_fp16.onnx_data", 958679040, "a3894ed55e4fcd7ce5d61b703e03bbac3d8e80183387f88a4e45da066be63e8c"),
    f("linoyts/Jeveration-int8-ONNX", "clip_text_fp16.onnx", 407922, "8f671f21748d5eba9a15b715d4ca0aef08211276b23557ded099c85a1ef12888"),
    f("linoyts/Jeveration-int8-ONNX", "clip_text_fp16.onnx_data", 246120960, "6236dd6307ff91802fbca75dadb577aea61b4da8d46e943e455bcbff8636ce39"),
    f("linoyts/Jeveration-int8-ONNX", "decoder_fp16.onnx", 476402, "5176b427d45c2087b0f0ed9b510d756a5edef529a67837aa43b550a56543e673"),
    f("linoyts/Jeveration-int8-ONNX", "decoder_fp16.onnx_data", 611481088, "b14c916e4b2e74dedf965100cdb0bb84a3a856a836e47104d8a2ab2f8f621cfe"),
    f("linoyts/Jeveration-int8-ONNX", "assets/codebook_std.bin", 2097152, "86944c4a5e6ff81c770bd2d2969b69f459aa405c95b607c13e1cf4f7f9e724ab"),
    f("linoyts/Jeveration-int8-ONNX", "assets/mask_emb.bin", 256, "65cc4e02bf7b09818aa59e84db5f458d83e67864c770bac3817c273fc7dc6876"),
    f("linoyts/Jeveration-int8-ONNX", "assets/sampling.json", 102, None),
    f("linoyts/Jeveration-int8-ONNX", "assets/prompt_template.json", 176, None),
    f("linoyts/Jeveration-int8-ONNX", "tokenizer/clip/tokenizer.json", 2224003, None, name="clip_tokenizer.json")],
   5.2, runtime="llama.cpp+onnx"),
]

with open(sys.argv[1], "w", encoding="utf-8") as fh:
    json.dump({"version": 1, "maxParamsB": MAX_PARAMS_B, "models": models}, fh, indent=1)
s = [x for x in models if x["suggested"] and x["minRamGb"] <= 16]
print(len(models), "models; suggested:", [x["id"] for x in s], round(sum(fl["sizeBytes"] for x in s for fl in x["files"]) / 1e9, 2), "GB")
