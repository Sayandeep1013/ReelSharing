#!/usr/bin/env python3
"""One-time ReelSharing GitHub signing setup. Run on your own computer."""
import argparse
import base64
import getpass
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

REPO = "Sayandeep1013/ReelSharing"
ENVIRONMENT = "android-release"
PROJECT = "rakdgyqkptufazzuefwc"
ALIAS = "reelsharing-release"

def run(args, step, *, data=None, env=None):
    result = subprocess.run(args, input=data, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, env=env, check=False)
    if result.returncode:
        raise SystemExit(f"{step} failed (exit {result.returncode}). No secrets were printed.")
    return result.stdout

def gh(args, step, *, data=None):
    return run(["gh", *args], step, data=data)

def valid_public_key(key):
    if re.fullmatch(r"sb_publishable_[a-zA-Z0-9_-]+", key):
        return True
    if not re.fullmatch(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", key):
        return False
    try:
        part = key.split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))
        return claims.get("role") == "anon" and claims.get("ref") == PROJECT
    except (ValueError, TypeError, AttributeError):
        return False

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--keystore", type=Path, required=True,
                        help="Private local path outside the Git checkout")
    parser.add_argument("--create", action="store_true",
                        help="Generate the first owner-controlled signing key; never overwrite")
    args = parser.parse_args()
    file = args.keystore.expanduser().resolve()
    if not file.parent.is_dir() or (args.create and file.exists()) or (not args.create and not file.is_file()):
        raise SystemExit("Provide an existing private folder; use --create for a new file only, or omit it to use an existing key.")
    if any((folder / ".git").is_file() or (folder / ".git" / "HEAD").is_file()
           for folder in (file.parent, *file.parent.parents)):
        raise SystemExit("Keep the keystore outside a Git checkout.")
    for tool in ("gh", "keytool"):
        if not shutil.which(tool):
            raise SystemExit(f"Install {tool} first (GitHub CLI and JDK 17 or newer).")
    if gh(["api", "user", "--jq", ".login"], "Checking GitHub CLI login").decode().strip().casefold() != "sayandeep1013":
        raise SystemExit("GitHub CLI must be signed in as Sayandeep1013.")
    gh(["api", f"repos/{REPO}/environments/{ENVIRONMENT}", "--silent"],
       f"Reading environment {ENVIRONMENT}; create it in GitHub Settings → Environments first")
    common = ["--repo", REPO, "--env", ENVIRONMENT]
    names = json.loads(gh(["secret", "list", *common, "--json", "name"], "Listing signing secret names"))
    if any(row["name"] == "ANDROID_KEYSTORE_BASE64" for row in names):
        raise SystemExit("A signing key is already configured. This script will not replace or rotate it.")
    variables = {v["name"]: v["value"] for v in json.loads(gh(
        ["variable", "list", *common, "--json", "name,value"], "Checking release variables"))}
    if args.create and variables.get("ANDROID_SIGNER_SHA256"):
        raise SystemExit("A release fingerprint is already configured. Reuse the matching keystore; don't generate a new one.")

    public_key = getpass.getpass("ReelSharing Supabase publishable key or legacy anon key (not service_role): ").strip()
    if not valid_public_key(public_key):
        raise SystemExit("Expected a public Supabase client key, not a secret/service_role key.")
    password = getpass.getpass("Keystore password (save it separately in your password manager): ")
    if len(password) < 12 or password != password.strip() or "\n" in password or "\r" in password:
        raise SystemExit("Use at least 12 characters with no line breaks or leading/trailing whitespace.")
    if args.create and password != getpass.getpass("Repeat the keystore password: "):
        raise SystemExit("Passwords did not match. No key was created.")
    keyenv = dict(os.environ, REELSHARING_STOREPASS=password)
    identity = ["-storetype", "PKCS12", "-keystore", str(file), "-alias", ALIAS,
                "-storepass:env", "REELSHARING_STOREPASS"]
    if args.create:
        # Reserve the new file in a private directory, refusing any existing file.
        # keytool requires a nonexistent path; never generate concurrently here.
        old_mask = os.umask(0o077)
        try:
            run(["keytool", "-genkeypair", *identity, "-keyalg", "RSA", "-keysize", "3072",
                 "-validity", "10000", "-dname", "CN=ReelSharing Release,O=ReelSharing"],
                "Creating the release keystore", env=keyenv)
        finally:
            os.umask(old_mask)
    cert = run(["keytool", "-exportcert", *identity], "Reading the public signing certificate", env=keyenv)
    fingerprint = hashlib.sha256(cert).hexdigest()
    current = re.sub(r"[:\s]", "", variables.get("ANDROID_SIGNER_SHA256", "")).lower()
    if current and current != fingerprint:
        raise SystemExit("This keystore does not match the configured release fingerprint.")
    settings = {
        "ANDROID_SIGNER_SHA256": fingerprint,
        "REELSHARING_SUPABASE_URL": f"https://{PROJECT}.supabase.co",
        "REELSHARING_SUPABASE_KEY": public_key,
        "REELSHARING_API_URL": "https://reelsharing-backend.onrender.com",
    }
    for name, value in settings.items():
        gh(["variable", "set", name, *common, "--body", value], f"Setting {name}")
    values = {
        "ANDROID_KEYSTORE_PASSWORD": password.encode(),
        "ANDROID_KEY_ALIAS": ALIAS.encode(),
        "ANDROID_KEY_PASSWORD": password.encode(),
        # Send the key last so a partial setup can safely be retried without --create.
        "ANDROID_KEYSTORE_BASE64": base64.b64encode(file.read_bytes()),
    }
    for name, value in values.items():
        gh(["secret", "set", name, *common], f"Setting {name}", data=value)
    print(f"Signing configured. Public certificate SHA-256: {fingerprint}")
    print("Keep a backup of the keystore and store the password separately. Share only the fingerprint.")

if __name__ == "__main__":
    main()

