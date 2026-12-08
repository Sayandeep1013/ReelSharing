type Failure = { reason: string; nextStep: string };

const uploadAlternative = "If you have a copy you’re allowed to upload, choose Upload File in the vault instead.";

export function processingFailure(platform: string, diagnostic: string | null): Failure {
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
