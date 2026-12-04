# Security and privacy

LocationLab is intended for authorized development and location simulation on devices you own or administer. Do not represent simulated data as verified physical presence. Do not add mechanisms to hide simulated-source metadata or defeat third-party integrity checks.

Never commit pairing records, device UDIDs, provisioning credentials, API tokens, Apple account information, private GPX files, raw receiver traces, or provider content whose redistribution is not authorized. A gitignore is not a security boundary. Review staged files and diffs before publishing. Use only invented coordinates in public fixtures. If a secret is exposed, revoke/rotate it immediately and notify the owner privately; removing the latest commit is insufficient.

Report sensitive issues to the repository owner through a private channel. Public issues must contain only synthetic reproductions and redacted evidence.
