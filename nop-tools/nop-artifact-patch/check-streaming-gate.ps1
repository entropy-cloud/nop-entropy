# Static streaming gate for nop-artifact-patch (plan 2669 Phase 6, design §7.11).
#
# Production hot paths (src/main of nop-artifact-patch-core / nop-artifact-patch-cli)
# must not buffer containers, entry payloads, or blobs in heap: no
# Files.readAllBytes / InputStream.readAllBytes / ByteArrayOutputStream
# carrying containers/payloads/blobs. Small, bounded metadata reads
# (manifest/signature envelopes within MAX_* limits) are explicitly allowed.
#
# Allowed residuals (file : reason), each bounded or compat-only:
#   container/ArtifactPatchContainerReader.java : readBounded() bounded byte-array
#       helper for manifest (<= MAX_MANIFEST_BYTES) and signature (<= 64 KiB)
#       envelope reads; also the bounded-read utility used by metadata readers.
#   container/BlobStore.java               : lazyMapView() compatibility
#       byte[] view (one blob at a time, test/legacy APIs only; production
#       hot paths use the streaming BlobStore methods).
#   container/PatchContainerWriter.java    : legacy write() byte[] API
#       (compat for tests/small legacy callers; create/merge use streaming
#       writeTo). Not reachable from CLI production paths.
#   sign/PatchSigner.java                  : canonical signature envelope
#       bytes (bounded, §8.3 envelope).
#
# Usage: pwsh -File check-streaming-gate.ps1   (exit 0 = pass)
param()
$ErrorActionPreference = 'Stop'
$roots = @(
    "$PSScriptRoot/nop-artifact-patch-core/src/main",
    "$PSScriptRoot/nop-artifact-patch-cli/src/main"
)
$allowlist = @(
    'container\ArtifactPatchContainerReader.java',
    'container\BlobStore.java',
    'container\PatchContainerWriter.java',
    'sign\PatchSigner.java'
)
$violations = @()
foreach ($root in $roots) {
    if (-not (Test-Path $root)) { continue }
    $hits = Get-ChildItem -Path $root -Recurse -Filter '*.java' |
        Select-String -Pattern 'readAllBytes|ByteArrayOutputStream'
    foreach ($h in $hits) {
        $rel = $h.Path.Substring($root.Length + 1)
        $allowed = $allowlist | Where-Object { $rel -like ('*' + $_) }
        if (-not $allowed) {
            $violations += "$($h.Path):$($h.LineNumber): $($h.Line.Trim())"
        }
    }
}
if ($violations.Count -gt 0) {
    Write-Host 'STREAMING GATE FAILED - unallowed heap-buffering usages:'
    $violations | ForEach-Object { Write-Host "  $_" }
    exit 1
}
Write-Host 'STREAMING GATE PASSED - only documented allowed residuals remain:'
$allowlist | ForEach-Object { Write-Host "  allowed: $_" }
exit 0
