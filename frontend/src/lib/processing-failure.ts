type Failure = { reason: string; nextStep: string };

const uploadAlternative = "If you have a copy you’re allowed to upload, choose Upload File in the vault instead.";

export function processingFailure(platform: string, diagnostic: string | null): Failure {
  const detail = diagnostic?.toLowerCase() ?? "";
  if (platform === "youtube" && /bot/.test(detail) && /confirm|sign.?in/.test(detail)) {
    return { reason: "YouTube blocked the automated fetch. The video was not downloaded.", nextStep: uploadAlternative };
  }
  if (platform === "youtube" && /blocked automated caption retrieval/.test(detail)) {
    return { reason: "YouTube blocked automated caption access. No note was generated.", nextStep: uploadAlternative };
  }
  if (platform === "youtube" && /captions|english captions/.test(detail)) {
    return { reason: "ReelSharing couldn’t get usable YouTube captions, so it didn’t generate a note from the title alone.", nextStep: uploadAlternative };
  }
  if (platform === "instagram" && /log.?in|sign.?in|private|cookies|authentication/.test(detail)) {
    return { reason: "Instagram required access the server doesn’t have. The reel was not downloaded.", nextStep: uploadAlternative };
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
