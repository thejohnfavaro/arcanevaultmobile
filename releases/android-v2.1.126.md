# Arcane Vault Android v2.1.126

## Added
- Bounded retry/backoff for transient marketplace network and HTTP failures.
- Independent atomic identifier checkpoints.

## Changed
- Market refresh defers while catalog import runs.
- Foreground promotion failure no longer immediately aborts a market refresh.

## Fixed
- Avoid redownloading completed identifier mappings after price-feed failure.

## Removed
- Large identifier mapping from preferences after successful checkpoint.
