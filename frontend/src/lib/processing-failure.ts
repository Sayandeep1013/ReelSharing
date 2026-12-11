type Failure = { reason: string; nextStep: string; settingsLink?: string };

const uploadAlternative = "If you have a copy you’re allowed to upload, choose Upload File in the vault instead.";

const AI_KEY_FAILURES: Record<string, Required<Failure> & { card: string }> = {
  needs_ai_key: {
    reason: "Your free reels are used up, so this save wasn’t processed. The link is still saved.",
    nextStep: "Add your free Groq key in Settings, then tap Retry this link.",
    settingsLink: "Add your AI key",
    card: "Add your AI key to process this",
  },
  ai_key_rejected: {
    reason: "Your AI key was rejected by the provider.",
    nextStep: "Update your key in Settings, then tap Retry this link.",
    settingsLink: "Update your key",
    card: "Your AI key was rejected",
  },
  ai_key_limited: {
    reason: "Your key hit its limit.",
    nextStep: "Try again later or update it, then tap Retry this link.",
    settingsLink: "Update your key",
    card: "Your AI key hit its limit",
  },
};

/** A short line for a note card, or null when the failure isn't about AI keys. */
export function aiKeyHint(errorCode: string | null | undefined): string | null {
  return (errorCode && AI_KEY_FAILURES[errorCode]?.card) || null;
}

export function processingFailure(platform: string, diagnostic: string | null, errorCode?: string | null): Failure {
  const aiKey = errorCode ? AI_KEY_FAILURES[errorCode] : undefined;
  if (aiKey) return aiKey;
  const detail = diagnostic?.toLowerCase() ?? "";
  if (/interrupted/.test(detail)) {
    return { reason: "Processing was interrupted because the server restarted.", nextStep: "Tap Retry this link. Nothing was lost." };
  }
  if (/ai summary step failed/.test(detail)) {
    return { reason: "The AI summary service didn’t respond.", nextStep: "Wait a minute, then tap Retry this link." };
  }
  if (/longer than the 3-minute/.test(detail)) {
    return { reason: "This video is longer than the 3-minute limit.", nextStep: uploadAlternative };
  }
  if (/did not produce a video|returned no video/.test(detail)) {
    return { reason: "The platform didn’t hand over the video.", nextStep: "Tap Retry this link: ReelSharing now reads the post’s caption instead." };
  }
  if (platform === "youtube" && /bot/.test(detail) && /confirm|sign.?in/.test(detail)) {
    return { reason: "YouTube blocked the automated fetch. The video was not downloaded.", nextStep: uploadAlternative };
  }
  if (platform === "youtube" && /blocked automated caption retrieval/.test(detail)) {
    return { reason: "YouTube blocked automated caption access. No note was generated.", nextStep: uploadAlternative };
  }
  if (platform === "youtube" && /captions|english captions/.test(detail)) {
    return { reason: "ReelSharing couldn’t get YouTube captions or a usable description, so it didn’t generate a note from the title alone.", nextStep: uploadAlternative };
  }
  if (platform === "instagram" && /log.?in|sign.?in|private|cookies|authentication/.test(detail)) {
    return { reason: "Instagram blocked the server, and the post’s caption couldn’t be read either (it may be private).", nextStep: "Tap Retry this link later, or upload a copy you’re allowed to use." };
  }
  if (/private (video|media)|members.only/.test(detail) && platform !== "upload") {
    return { reason: "The video isn’t available to ReelSharing.", nextStep: uploadAlternative };
  }
  return {
    reason: "ReelSharing couldn’t finish processing this video.",
    nextStep: platform === "upload"
      ? "Try uploading a supported video file again."
      : "Check that the link still works, or upload a video file you’re allowed to use.",
  };
}
