#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Auditoría en vivo (Health-Check) para canales FTA y satelitales en español (XPluto TV v2.6.1).
- Timeout estricto de conexión/lectura: 4.0 segundos.
- Validación HTTP 200/206 + Content-Type de streaming/m3u8.
- Resolución de playlist maestra (#EXT-X-STREAM-INF) si aplica.
- Comprobación de fragmentos activos (.ts / .m4s) en el manifiesto y lectura de cabecera/bytes del primer fragmento.
- Descarte automático de canales caídos, geobloqueados o con latencia excesiva.
- Genera dist/canales_fta_validados.json y sincroniza app/src/main/assets/live_es_curated.json.
"""

import asyncio
from collections import Counter
import gzip
import json
import os
import re
import time
from urllib.parse import urljoin, urlparse

import aiohttp

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
INPUT_CURATED = os.path.join(BASE_DIR, "app", "src", "main", "assets", "live_es_curated.json")
OUTPUT_VALIDATED = os.path.join(BASE_DIR, "dist", "canales_fta_validados.json")
OUTPUT_DIST_CURATED = os.path.join(BASE_DIR, "dist", "live_es_curated.json")
OUTPUT_ASSET_CURATED = os.path.join(BASE_DIR, "app", "src", "main", "assets", "live_es_curated.json")
OUTPUT_DIST_EPG = os.path.join(BASE_DIR, "dist", "epg_es.json")
OUTPUT_ASSET_EPG = os.path.join(BASE_DIR, "app", "src", "main", "assets", "epg_es.json")
OUTPUT_DIST_MANIFEST = os.path.join(BASE_DIR, "dist", "manifest.json")
OUTPUT_ASSET_MANIFEST = os.path.join(BASE_DIR, "app", "src", "main", "assets", "manifest.json")

TIMEOUT_SEC = 4.0
MAX_CONCURRENCY = 90
MAX_PER_HOST = 4

HEADERS = {
    "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
    "Accept": "application/vnd.apple.mpegurl, application/x-mpegurl, application/octet-stream, */*",
}

ALLOWED_CONTENT_TYPES = (
    "application/vnd.apple.mpegurl",
    "application/x-mpegurl",
    "vnd.apple.mpegurl",
    "audio/mpegurl",
    "audio/x-mpegurl",
    "application/mpegurl",
    "video/mp2t",
    "video/mp4",
    "application/octet-stream",
    "text/plain",
)

REJECTED_CONTENT_TYPES = (
    "text/html",
    "application/json",
    "application/xml",
    "text/xml",
    "image/",
)

SEGMENT_EXT_RE = re.compile(r"\.(ts|m4s|cmfv|cmfa)(?:$|[?#&])", re.IGNORECASE)
EXT_X_MAP_RE = re.compile(r'#EXT-X-MAP:[^\n]*URI="([^"]+)"', re.IGNORECASE)


def is_valid_m3u8_content_type(content_type: str) -> bool:
    ct = (content_type or "").split(";")[0].strip().lower()
    if not ct:
        return True  # Algunos servidores embebidos no envían Content-Type pero sirven #EXTM3U válido
    if any(rej in ct for rej in REJECTED_CONTENT_TYPES):
        return False
    return any(ok in ct for ok in ALLOWED_CONTENT_TYPES)


def extract_variant_urls(playlist_text: str, base_url: str) -> list[str]:
    variants = []
    lines = [ln.strip() for ln in playlist_text.splitlines() if ln.strip()]
    for idx, ln in enumerate(lines):
        if ln.startswith("#EXT-X-STREAM-INF"):
            for j in range(idx + 1, len(lines)):
                nxt = lines[j]
                if not nxt.startswith("#"):
                    variants.append(urljoin(base_url, nxt))
                    break
    return variants


def extract_ts_m4s_segments(playlist_text: str, base_url: str) -> list[tuple[str, str]]:
    """Devuelve lista de (segment_url, ext) con segmentos .ts / .m4s presentes en el manifiesto."""
    segments = []
    for m in EXT_X_MAP_RE.finditer(playlist_text):
        seg_url = urljoin(base_url, m.group(1).strip())
        m_ext = SEGMENT_EXT_RE.search(urlparse(seg_url).path + ("?" + urlparse(seg_url).query if urlparse(seg_url).query else ""))
        if m_ext:
            segments.append((seg_url, m_ext.group(1).lower()))

    lines = [ln.strip() for ln in playlist_text.splitlines() if ln.strip()]
    saw_extinf = False
    for ln in lines:
        if ln.startswith("#EXTINF:"):
            saw_extinf = True
            continue
        if ln.startswith("#"):
            continue
        if saw_extinf:
            seg_url = urljoin(base_url, ln)
            target = urlparse(seg_url).path + ("?" + urlparse(seg_url).query if urlparse(seg_url).query else "")
            m_ext = SEGMENT_EXT_RE.search(target)
            if m_ext:
                segments.append((seg_url, m_ext.group(1).lower()))
            saw_extinf = False
    return segments


async def fetch_text_limited(session: aiohttp.ClientSession, url: str, max_bytes: int = 262144):
    timeout = aiohttp.ClientTimeout(total=TIMEOUT_SEC, connect=TIMEOUT_SEC, sock_connect=TIMEOUT_SEC, sock_read=TIMEOUT_SEC)
    async with session.get(url, headers=HEADERS, timeout=timeout, allow_redirects=True) as resp:
        status = resp.status
        ct = resp.headers.get("Content-Type", "")
        final_url = str(resp.url)
        if status not in (200, 206):
            return status, ct, final_url, ""
        if not is_valid_m3u8_content_type(ct):
            return status, ct, final_url, ""
        raw = await resp.content.read(max_bytes)
        text = raw.decode("utf-8", errors="replace")
        return status, ct, final_url, text


async def probe_segment(session: aiohttp.ClientSession, seg_url: str) -> tuple[bool, str]:
    timeout = aiohttp.ClientTimeout(total=TIMEOUT_SEC, connect=TIMEOUT_SEC, sock_connect=TIMEOUT_SEC, sock_read=TIMEOUT_SEC)
    seg_headers = dict(HEADERS)
    seg_headers["Range"] = "bytes=0-2047"
    async with session.get(seg_url, headers=seg_headers, timeout=timeout, allow_redirects=True) as resp:
        if resp.status not in (200, 206):
            return False, f"seg_http_{resp.status}"
        ct = (resp.headers.get("Content-Type", "") or "").lower()
        if any(rej in ct for rej in REJECTED_CONTENT_TYPES):
            return False, f"seg_bad_ct:{ct}"
        chunk = await resp.content.read(1024)
        if not chunk:
            return False, "seg_empty"
        return True, "ok"


async def validate_single_url(session: aiohttp.ClientSession, url: str) -> tuple[bool, str, dict]:
    t0 = time.perf_counter()
    try:
        status, ct, final_url, text = await fetch_text_limited(session, url)
        if status in (401, 403, 451):
            return False, f"geo_or_auth_{status}", {}
        if status not in (200, 206):
            return False, f"http_{status}", {}
        if not is_valid_m3u8_content_type(ct):
            return False, f"bad_content_type:{ct.split(';')[0].strip()}", {}
        if "#EXTM3U" not in text[:512]:
            return False, "not_extm3u", {}

        media_url = final_url
        media_text = text
        media_ct = ct

        # Si es playlist maestra, resolver la primera variante
        variants = extract_variant_urls(text, final_url)
        if variants and "#EXTINF:" not in text:
            v_status, v_ct, v_final, v_text = await fetch_text_limited(session, variants[0])
            if v_status in (401, 403, 451):
                return False, f"variant_geo_or_auth_{v_status}", {}
            if v_status not in (200, 206):
                return False, f"variant_http_{v_status}", {}
            if not is_valid_m3u8_content_type(v_ct) or "#EXTM3U" not in v_text[:512]:
                return False, "variant_invalid_m3u8", {}
            media_url = v_final
            media_text = v_text
            media_ct = v_ct

        segments = extract_ts_m4s_segments(media_text, media_url)
        if not segments:
            return False, "no_ts_m4s_segments", {}

        seg_url, seg_ext = segments[0]
        seg_ok, seg_reason = await probe_segment(session, seg_url)
        if not seg_ok:
            return False, seg_reason, {}

        latency_ms = int((time.perf_counter() - t0) * 1000)
        if latency_ms > int(TIMEOUT_SEC * 1000):
            return False, "excessive_latency", {}

        return True, "ok", {
            "http_status": status,
            "content_type": (media_ct or ct).split(";")[0].strip(),
            "segment_type": seg_ext,
            "latency_ms": latency_ms,
        }
    except asyncio.TimeoutError:
        return False, "timeout_4s", {}
    except aiohttp.ClientSSLError:
        return False, "ssl_error", {}
    except aiohttp.ClientError:
        return False, "connection_error", {}
    except Exception:
        return False, "unexpected_error", {}


async def validate_channel(sem: asyncio.Semaphore, session: aiohttp.ClientSession, ch: dict):
    async with sem:
        candidates = [(ch["url"], ch.get("res", "Auto"), ch.get("source", "FTA"))]
        for b in ch.get("backup_urls", []):
            if b.get("url"):
                candidates.append((b["url"], b.get("res", "Auto"), b.get("source", ch.get("source", "FTA"))))

        best_reason = "no_url"
        for idx, (cand_url, cand_res, cand_src) in enumerate(candidates):
            ok, reason, meta = await validate_single_url(session, cand_url)
            if ok:
                updated = dict(ch)
                updated["url"] = cand_url
                updated["res"] = cand_res
                updated["source"] = cand_src
                updated["provider"] = cand_src
                # Mantener solo respaldos distintos al elegido
                updated["backup_urls"] = [
                    b for b in ch.get("backup_urls", [])
                    if b.get("url") and b["url"] != cand_url
                ]
                return True, reason, updated, meta
            if idx == 0:
                best_reason = reason
        return False, best_reason, ch, {}


async def run_audit(channels: list[dict]):
    connector = aiohttp.TCPConnector(limit=MAX_CONCURRENCY, limit_per_host=MAX_PER_HOST)
    sem = asyncio.Semaphore(MAX_CONCURRENCY)
    async with aiohttp.ClientSession(connector=connector) as session:
        tasks = [validate_channel(sem, session, ch) for ch in channels]
        return await asyncio.gather(*tasks)


def save_json(path: str, data: dict, write_gz: bool = False):
    raw = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    with open(path, "wb") as f:
        f.write(raw)
    if write_gz:
        with gzip.open(f"{path}.gz", "wb") as gz:
            gz.write(raw)


def main():
    t_start = time.perf_counter()
    with open(INPUT_CURATED, encoding="utf-8") as f:
        channels = json.load(f).get("channels", [])

    print(f"Iniciando auditoría en vivo de {len(channels)} canales FTA/TDT (timeout={TIMEOUT_SEC}s, concurrencia={MAX_CONCURRENCY})...")
    results = asyncio.run(run_audit(channels))

    surviving = []
    validated_export = []
    drop_reasons = Counter()
    seg_types = Counter()

    for ok, reason, ch, meta in results:
        if not ok:
            drop_reasons[reason] += 1
            continue
        surviving.append(ch)
        seg_types[meta.get("segment_type", "ts")] += 1
        validated_export.append({
            "id": ch["id"],
            "tvg_id": ch.get("tvg_id", ""),
            "name": ch["name"],
            "cat": ch["cat"],
            "country": ch.get("country", "Otros"),
            "origin": ch.get("origin", ch.get("country", "Otros")),
            "source": ch.get("source", "FTA"),
            "provider": ch.get("provider", ch.get("source", "FTA")),
            "belt": ch.get("belt", "Eutelsat"),
            "res": ch.get("res", "Auto"),
            "abr": ch.get("abr", False),
            "logo": ch.get("logo", ""),
            "url": ch["url"],
            "backup_urls": ch.get("backup_urls", []),
            "latency_ms": meta.get("latency_ms", 0),
            "content_type": meta.get("content_type", ""),
            "segment_type": meta.get("segment_type", "ts"),
        })

    # Ordenar por latencia/resolución manteniendo calidad
    surviving_ids = {c["id"] for c in surviving}

    # Actualizar dist/canales_fta_validados.json
    validated_payload = {
        "updated": int(time.time()),
        "timeout_sec": TIMEOUT_SEC,
        "total_tested": len(channels),
        "total_valid": len(surviving),
        "total_discarded": len(channels) - len(surviving),
        "discard_reasons": dict(drop_reasons),
        "channels": validated_export,
    }
    save_json(OUTPUT_VALIDATED, validated_payload, write_gz=False)

    # Sincronizar live_es_curated.json en dist/ y app/src/main/assets/
    curated_payload = {"channels": surviving}
    save_json(OUTPUT_DIST_CURATED, curated_payload, write_gz=True)
    save_json(OUTPUT_ASSET_CURATED, curated_payload, write_gz=False)

    # Sincronizar EPG con canales sobrevivientes
    epg_covered = 0
    if os.path.exists(OUTPUT_DIST_EPG):
        with open(OUTPUT_DIST_EPG, encoding="utf-8") as f:
            epg_raw = json.load(f)
        filtered_epg = {
            cid: progs
            for cid, progs in epg_raw.get("channels", {}).items()
            if cid in surviving_ids
        }
        epg_covered = len(filtered_epg)
        epg_payload = {"updated": epg_raw.get("updated", int(time.time())), "channels": filtered_epg}
        save_json(OUTPUT_DIST_EPG, epg_payload, write_gz=True)
        save_json(OUTPUT_ASSET_EPG, epg_payload, write_gz=False)

    # Sincronizar manifest.json
    if os.path.exists(OUTPUT_DIST_MANIFEST):
        with open(OUTPUT_DIST_MANIFEST, encoding="utf-8") as f:
            manifest = json.load(f)
        manifest.update({
            "updated": int(time.time()),
            "version": "2.6.1-fta",
            "curated_count": len(surviving),
            "channels_with_backups_count": sum(1 for c in surviving if c.get("backup_urls")),
            "epg_channels_count": epg_covered,
            "epg_coverage_pct": round((epg_covered / max(1, len(surviving))) * 100.0, 1),
            "v1_protected_in_curated": sum(1 for c in surviving if c.get("protected_v1")),
            "country_counts": dict(Counter(c.get("country", "Otros") for c in surviving)),
            "category_counts": dict(Counter(c.get("cat", "Entretenimiento") for c in surviving)),
            "source_counts": dict(Counter(c.get("source", "FTA") for c in surviving)),
            "belt_counts": dict(Counter(c.get("belt", c.get("source", "FTA")) for c in surviving)),
            "res_counts": dict(Counter(c.get("res", "Auto") for c in surviving)),
        })
        save_json(OUTPUT_DIST_MANIFEST, manifest, write_gz=True)
        save_json(OUTPUT_ASSET_MANIFEST, manifest, write_gz=False)

    elapsed = time.perf_counter() - t_start
    print(f"\n=== RESULTADO AUDITORÍA EN VIVO ({elapsed:.2f}s) ===")
    print(f"Total evaluados:   {len(channels)}")
    print(f"Vivos validados:   {len(surviving)}")
    print(f"Descartados:       {len(channels) - len(surviving)}")
    print(f"Segmentos activos: {dict(seg_types)}")
    print(f"Por fuente:        {dict(Counter(c.get('source', 'FTA') for c in surviving))}")
    print(f"Por cinturón sat:  {dict(Counter(c.get('belt', '') for c in surviving))}")
    print(f"Por país:          {dict(Counter(c.get('country', '') for c in surviving))}")
    print(f"Motivos descarte:  {dict(drop_reasons)}")
    print(f"EPG sincronizada:  {epg_covered}/{len(surviving)} canales")
    print(f"Archivo generado:  {OUTPUT_VALIDATED}")


if __name__ == "__main__":
    main()
