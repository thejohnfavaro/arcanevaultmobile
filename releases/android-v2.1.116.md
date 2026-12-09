# Arcane Vault Android v2.1.116

## Added
- Smart catalog update checks using Scryfall dataset timestamps and persistent sync history.
- Manual check for updates alongside forced full synchronization.

## Changed
- Automatic checks skip unchanged datasets and avoid redundant completion notifications.
- Temporary network failures retry with exponential backoff, up to two retries.

## Fixed
- Updated regression coverage for smart sync widget refresh behavior.
- Dataset identity is saved atomically with the imported catalog.

## Removed
- Redundant automatic catalog downloads when the source has not changed.
