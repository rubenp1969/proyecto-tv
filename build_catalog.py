#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Motor de Ingestión Multi-Fuente v2.2 Oficial (XPluto TV)
- Auditoría y Rescate de canales v1.0 desde historial Git (timeout 4.5s + 2 reintentos, prioridad protegida).
- Fuentes FAST y abiertas en español (Pluto, Samsung, Plex, DistroTV, Roku, Xumo, Runtime/Canela/Rakuten, Free-TV, TDTChannels, 21 países iptv-org + spa.m3u).
- Etiquetado de cinturón satelital (Hispasat/Astra, Tupac Katari, ARSAT, Eutelsat, Galaxy 19) o plataforma FAST.
- Deduplicación inteligente por canal ordenando streams vivos (2160p>1080p>720p>576p>480p>360p>Auto, ABR y HTTPS) con hasta 3 backup_urls.
- 12 canales oficiales YouTube Live en español (stream_type="youtube_live", yt_channel_id) preservados sin descarte en Cloud Shell.
- Motor EPG XMLTV + TDTChannels JSON (-2h a +24h, compacto < 2 MB) en dist/epg_es.json.
- VOD Clásico & Retro (Star Trek / Viaje a las Estrellas, El Fugitivo, Los Invasores, Westerns, Cine de Oro, Comiquitas) desde Archive.org.
"""

import asyncio
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import gzip
import hashlib
import html
import json
import os
import re
import subprocess
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
import uuid
import xml.etree.ElementTree as ET

try:
    import aiohttp
except ImportError:
    aiohttp = None

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
OUTPUT_DIR = os.path.join(BASE_DIR, "dist")
SERIES_DETAIL_DIR = os.path.join(OUTPUT_DIR, "series")
CATALOG_BASE_URL = os.environ.get(
    "CATALOG_BASE_URL",
    "https://raw.githubusercontent.com/rubenp1969/proyecto-tv/main/dist",
)

VALIDATION_TIMEOUT_SEC = 2.5
RESCUE_TIMEOUT_SEC = 4.5
RESCUE_RETRIES = 2
STREAM_READ_BYTES = 8192
CURATED_MAX_CHANNELS = 1500
MAX_STREAM_CONCURRENCY = 110
MAX_LOGO_CONCURRENCY = 80
MAX_PER_HOST_STREAM = 6
MAX_PER_HOST_LOGO = 4
MAX_LOGO_BYTES = 2 * 1024 * 1024
EPG_MAX_BYTES = 1_900_000  # Mantener epg_es.json por debajo de 2 MB

DEFAULT_HEADERS = {
    "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
    "Accept": "application/json, text/plain, */*",
}

PAISES = (
    "Venezuela",
    "España",
    "México",
    "Argentina",
    "Colombia",
    "Chile",
    "EE.UU. Latino",
    "Otros",
)

CATEGORIAS = (
    "Cine Clásico",
    "Cine",
    "Series y Novelas",
    "Noticias",
    "Entretenimiento",
    "Deportes",
    "Documentales",
    "Infantil",
    "Música",
)

HISPANIC_COUNTRY_CODES = {
    "VE": "Venezuela", "ES": "España", "MX": "México", "AR": "Argentina",
    "CO": "Colombia", "CL": "Chile", "US": "EE.UU. Latino",
    "PE": "Otros", "EC": "Otros", "UY": "Otros", "PY": "Otros",
    "BO": "Otros", "DO": "Otros", "CR": "Otros", "PA": "Otros",
    "PR": "Otros", "GT": "Otros", "HN": "Otros", "SV": "Otros",
    "NI": "Otros", "CU": "Otros", "GQ": "Otros",
}

YOUTUBE_LIVE_CHANNELS = [
    {"name": "DW Español", "yt_channel_id": "UCjpdPMightZOzuc6peBPopoQ", "country": "Otros", "country_code": "ES", "cat": "Noticias"},
    {"name": "France 24 ES", "yt_channel_id": "UCUdOoVWuWmgo1wByzcsyKDQ", "country": "Otros", "country_code": "ES", "cat": "Noticias"},
    {"name": "TN", "yt_channel_id": "UCj6PcyLvpnIRT_2W_mwa9Aw", "country": "Argentina", "country_code": "AR", "cat": "Noticias"},
    {"name": "C5N", "yt_channel_id": "UCFgk2Q2mVO1BklRQhSv6p0w", "country": "Argentina", "country_code": "AR", "cat": "Noticias"},
    {"name": "Milenio", "yt_channel_id": "UCFxHplbcoJK9m70c4VyTIxg", "country": "México", "country_code": "MX", "cat": "Noticias"},
    {"name": "Foro TV", "yt_channel_id": "UCUsm-fannqOY02PNN67C0KA", "country": "México", "country_code": "MX", "cat": "Noticias"},
    {"name": "Meganoticias", "yt_channel_id": "UCkccyEbqhhM3uKOI6Shm-4Q", "country": "Chile", "country_code": "CL", "cat": "Noticias"},
    {"name": "Caracol", "yt_channel_id": "UC2Xq2PK-got3Rtz9ZJ32hLQ", "country": "Colombia", "country_code": "CO", "cat": "Noticias"},
    {"name": "24H TVN", "yt_channel_id": "UCTXNz3gjAypWp3EhlIATEJQ", "country": "Chile", "country_code": "CL", "cat": "Noticias"},
    {"name": "RTVE Noticias", "yt_channel_id": "UC7TNsH278d_B5X51a_xN1vQ", "country": "España", "country_code": "ES", "cat": "Noticias"},
    {"name": "Euronews ES", "yt_channel_id": "UCyoGb3SMlTlGMJS3mt5r7cQ", "country": "España", "country_code": "ES", "cat": "Noticias"},
    {"name": "A24", "yt_channel_id": "UCR9120YBAqMfntqgRTKmkjQ", "country": "Argentina", "country_code": "AR", "cat": "Noticias"},
]

PLUTO_REGIONS = {
    "es": {"ip": "81.33.0.1", "country": "España", "mixed_lang": False},
    "mx": {"ip": "187.188.0.1", "country": "México", "mixed_lang": False},
    "ar": {"ip": "181.46.0.1", "country": "Argentina", "mixed_lang": False},
    "cl": {"ip": "190.160.0.1", "country": "Chile", "mixed_lang": False},
    "us": {"ip": "66.249.64.1", "country": "EE.UU. Latino", "mixed_lang": True},
    "ca": {"ip": "99.224.0.1", "country": "Otros", "mixed_lang": True},
}

M3U_SOURCES = [
    {"source": "FTA", "country": "Venezuela", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/ve.m3u"},
    {"source": "TDT", "country": "España", "mixed_lang": False, "url": "https://www.tdtchannels.com/lists/tv.m3u8"},

    # Pluto TV FAST
    {"source": "Pluto", "country": "España", "mixed_lang": False, "url": "https://i.mjh.nz/PlutoTV/es.m3u8"},
    {"source": "Pluto", "country": "México", "mixed_lang": False, "url": "https://i.mjh.nz/PlutoTV/mx.m3u8"},
    {"source": "Pluto", "country": "Argentina", "mixed_lang": False, "url": "https://i.mjh.nz/PlutoTV/ar.m3u8"},
    {"source": "Pluto", "country": "Chile", "mixed_lang": False, "url": "https://i.mjh.nz/PlutoTV/cl.m3u8"},
    {"source": "Pluto", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://i.mjh.nz/PlutoTV/us.m3u8"},
    {"source": "Pluto", "country": "Otros", "mixed_lang": True, "url": "https://i.mjh.nz/PlutoTV/ca.m3u8"},
    {"source": "Pluto", "country": "España", "mixed_lang": False, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_es.m3u"},
    {"source": "Pluto", "country": "México", "mixed_lang": False, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_mx.m3u"},
    {"source": "Pluto", "country": "Argentina", "mixed_lang": False, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_ar.m3u"},
    {"source": "Pluto", "country": "Chile", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_cl.m3u"},
    {"source": "Pluto", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_us.m3u"},
    {"source": "Pluto", "country": "Otros", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_ca.m3u"},

    # Samsung TV Plus
    {"source": "Samsung", "country": "España", "mixed_lang": False, "url": "https://i.mjh.nz/SamsungTVPlus/es.m3u8"},
    {"source": "Samsung", "country": "México", "mixed_lang": False, "url": "https://i.mjh.nz/SamsungTVPlus/mx.m3u8"},
    {"source": "Samsung", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://i.mjh.nz/SamsungTVPlus/us.m3u8"},
    {"source": "Samsung", "country": "Otros", "mixed_lang": True, "url": "https://i.mjh.nz/SamsungTVPlus/ca.m3u8"},
    {"source": "Samsung", "country": "España", "mixed_lang": False, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/samsungtvplus_es.m3u"},
    {"source": "Samsung", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/samsungtvplus_us.m3u"},
    {"source": "Samsung", "country": "Otros", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/samsungtvplus_ca.m3u"},

    # Plex Live
    {"source": "Plex", "country": "España", "mixed_lang": True, "url": "https://i.mjh.nz/Plex/es.m3u8"},
    {"source": "Plex", "country": "México", "mixed_lang": True, "url": "https://i.mjh.nz/Plex/mx.m3u8"},
    {"source": "Plex", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://i.mjh.nz/Plex/us.m3u8"},
    {"source": "Plex", "country": "España", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plex_es.m3u"},
    {"source": "Plex", "country": "México", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plex_mx.m3u"},
    {"source": "Plex", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plex_us.m3u"},

    # DistroTV, Roku, Xumo, Runtime/Canela/Rakuten abiertos
    {"source": "DistroTV", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://www.apsattv.com/distro.m3u"},
    {"source": "Roku", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/roku_all.m3u"},
    {"source": "Xumo", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://raw.githubusercontent.com/BuddyChewChew/xumo-playlist-generator/main/playlists/xumo_playlist.m3u"},
    {"source": "Runtime", "country": "Otros", "mixed_lang": True, "url": "https://www.apsattv.com/lg.m3u"},

    # Free-TV/IPTV + iptv-org
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "free_tv_filter": True, "url": "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"},
    {"source": "FTA", "country": "México", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/mx.m3u"},
    {"source": "FTA", "country": "Argentina", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/ar.m3u"},
    {"source": "FTA", "country": "Colombia", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/co.m3u"},
    {"source": "FTA", "country": "Chile", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/cl.m3u"},
    {"source": "FTA", "country": "España", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/es.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/pe.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/ec.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/uy.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/py.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/bo.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/do.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/cr.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/pa.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/pr.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/gt.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/hn.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/sv.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/ni.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/cu.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/countries/gq.m3u"},
    {"source": "FTA", "country": "EE.UU. Latino", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/countries/us.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": False, "url": "https://iptv-org.github.io/iptv/languages/spa.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/classic.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/movies.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/series.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/documentary.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/kids.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/music.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/news.m3u"},
    {"source": "FTA", "country": "Otros", "mixed_lang": True, "url": "https://iptv-org.github.io/iptv/categories/sports.m3u"},
]

SAMSUNG_CHANNELS_JSON_URL = "https://raw.githubusercontent.com/matthuisman/i.mjh.nz/master/SamsungTVPlus/.channels.json.gz"

EPG_XMLTV_URLS = [
    ("Pluto ES", "https://i.mjh.nz/PlutoTV/es.xml.gz"),
    ("Pluto MX", "https://i.mjh.nz/PlutoTV/mx.xml.gz"),
    ("Pluto AR", "https://i.mjh.nz/PlutoTV/ar.xml.gz"),
    ("Pluto CL", "https://i.mjh.nz/PlutoTV/cl.xml.gz"),
    ("Pluto US", "https://i.mjh.nz/PlutoTV/us.xml.gz"),
    ("Samsung ES", "https://i.mjh.nz/SamsungTVPlus/es.xml.gz"),
    ("Samsung MX", "https://i.mjh.nz/SamsungTVPlus/mx.xml.gz"),
    ("Samsung US", "https://i.mjh.nz/SamsungTVPlus/us.xml.gz"),
    ("Plex ES", "https://i.mjh.nz/Plex/es.xml.gz"),
    ("Plex MX", "https://i.mjh.nz/Plex/mx.xml.gz"),
    ("Plex US", "https://i.mjh.nz/Plex/us.xml.gz"),
    ("TDT XML", "https://www.tdtchannels.com/epg/TV.xml.gz"),
]
TDT_EPG_JSON_URL = "https://www.tdtchannels.com/epg/TV.json"

CATEGORY_RULES = [
    ("Noticias", [
        "noticia", "news", "24h", "24 horas", "dw", "france 24", "telesur",
        "globovisión", "globovision", "cnn", "milenio", "adn", "euronews",
        "actualidad", "informativo", "tn ", "todo noticias", "c5n", "ntn24",
        "rtve 24", "canal 24", "el tiempo", "a24", "crónica", "cronica", "cgtn español",
    ]),
    ("Deportes", [
        "deporte", "sport", "fútbol", "futbol", "motor", "boxeo", "fifa",
        "realmadrid", "real madrid", "espn", "fox sports", "tyc", "beisbol",
        "béisbol", "gol", "lucha", "ufc", "wwe", "tenis", "teledeporte", "win sports",
        "bein sports", "tudn",
    ]),
    ("Infantil", [
        "infantil", "kids", "niños", "ninos", "anime", "nick", "junior",
        "clan", "boing", "dibujos", "cartoon", "disney", "bob esponja",
        "dora", "pocoyo", "pocoyó", "peppa", "pokemon", "pokémon", "avatar",
        "123tv", "chicos", "toons", "baby", "pitufos", "popeye", "toon goggles",
    ]),
    ("Música", [
        "música", "musica", "music", "mtv", "vh1", "htv", "telehit", "vevo",
        "bandamax", "radio", "hits", "rock", "pop", "salsa", "cumbia",
        "clásica", "clasica", "concierto", "qello", "sol música",
        "sol musica", "latino hits", "jaripeo", "retromusica", "romance latino", "billboard",
    ]),
    ("Documentales", [
        "documental", "docu", "historia", "history", "ciencia", "naturaleza",
        "wild", "planeta", "animal", "viaje", "travel", "discover", "natgeo",
        "national geographic", "cultura", "arte", "educa", "conocimiento", "biografía",
        "crimen e investigación", "crimen e investigacion", "curiosidades",
    ]),
    ("Cine Clásico", [
        "cine clásico", "cine clasico", "cine de oro", "golden age", "western",
        "film noir", "años 60", "años 70", "años 80", "cinevault",
        "runtime clásico", "runtime clasico", "canela.tv clásicos", "canela clasicos",
        "pluto tv cine clásico", "pluto tv cine clasico", "cine antiguo",
        "películas del oeste", "peliculas del oeste", "xtrema cine clasico",
        "cine retro", "clásico", "clasico", "vintage", "grjngo",
    ]),
    ("Cine", [
        "cine", "movie", "película", "pelicula", "film", "acción", "accion",
        "terror", "horror", "scifi", "sci-fi", "suspenso", "thriller", "comedia",
        "runtime", "rakuten", "canela", "sony cine", "cinelatino", "de película",
        "de pelicula", "cinema", "hollywood", "estrenos", "top movies", "drama",
        "vix cine", "amc ", "cinemax", "cinecanal", "cinedios", "cindie",
    ]),
    ("Series y Novelas", [
        "serie", "novela", "telenovela", "sitcom", "policiaca", "crimen",
        "misterio", "reality", "telenovelas", "dorama", "k-drama", "kdrama",
        "corazón", "corazon", "pasiones", "tl novelas", "al salir de clase",
        "ana y los 7", "el chavo", "chespirito", "hechizada", "mi bella genio",
        "macgyver", "series retro", "cops en español", "dramon", "axn", "star trek",
    ]),
]

NON_SPANISH_TAG_RE = re.compile(
    r"(?:@(?:en|eng|uk|gb|ca|au|nz|in|pt|br|ee|est|fr|de|at|ch|it|nl|se|no|dk|fi|pl|ru|tr|ua|kr|jp|cn|ro|gr|cz|hu|sk|ar-en)\b|"
    r"[\(\[](?:en|eng|english|ingl[eé]s|pt|por|portugu[eê]s|portuguese|br|brasil|brazil|portugal|"
    r"ee|est|eesti|estonia|estonian|fr|fra|french|fran[cç]ais|france|quebec|"
    r"de|ger|german|deutsch|germany|austria|schweiz|switzerland|"
    r"it|ita|italian|italiano|italy|uk|gb|finland|sweden|norway|denmark|netherlands|dutch|poland|polish|russia|russian|ru|arab|arabic|turkish|korean|hindi|tamil|telugu|hausa|yoruba)[\)\]]|"
    r"\b(?:english|portugu[eê]s|portuguese|fran[cç]ais|french|deutsch|german|italiano|italian|eesti|estonia|estonian|"
    r"austria|germany|switzerland|netherlands|finland|sweden|norway|denmark|poland|brazil|brasil|russian|arabic|arab|hausa|yoruba)\b)",
    re.IGNORECASE,
)

NON_SPANISH_TVG_SUFFIX_RE = re.compile(
    r"\.(?:uk|gb|br|pt|ee|fr|de|at|ch|it|nl|se|no|dk|fi|pl|ru|tr|ua|au|nz|ca|in|jp|kr|cn|ro|cz|gr|hu)(?:@|$)",
    re.IGNORECASE,
)

NON_SPANISH_TVG_AT_RE = re.compile(
    r"@(?:EN|ENG|UK|GB|CA|AU|NZ|IN|PT|BR|EE|FR|DE|AT|CH|IT|NL|SE|NO|DK|FI|PL|RU|TR|UA|ARAB)\b",
    re.IGNORECASE,
)

NON_SPANISH_CHANNEL_PREFIXES = (
    "bbc ", "itv", "channel 4", "channel 5", "sky news", "gb news", "abc news",
    "cbs news", "nbc ", "fox news", "cnbc", "msnbc", "cbc ", "globo", "band ", "sbt",
    "record tv", "rede ", "cnn brasil", "jovem pan", "etv ", "kanal 2", "tv3 ",
    "france 2", "france 3", "france 5", "tf1", "m6 ", "bfm", "arte ", "ard ",
    "zdf", "rtl", "prosieben", "sat.1", "rai ", "mediaset", "la7", "canale 5",
    "italia 1", "rete 4", "nhk", "arirang", "cgtn documentary", "al jazeera english",
)

POSITIVE_SPANISH_RE = re.compile(
    r"(?:[áéíóúñü¿¡]|"
    r"\b(?:español|espanol|castellano|latino|latam|hispano|en español|en espanol|"
    r"cine|pel[íi]cula|pel[íi]culas|pelculas|series|novela|novelas|telenovela|telenovelas|noticias|deportes|"
    r"infantil|m[úu]sica|documental|cl[áa]sico|clasico|cl[áa]sicos|clasicos|entretenimiento|"
    r"telemundo|univision|univisi[óo]n|unim[áa]s|galavisi[óo]n|estrella|canela|vix|runtime|"
    r"azteca|televisa|las estrellas|milenio|multimedios|imagen|"
    r"rtve|la 1|la 2|antena 3|cuatro|telecinco|lasexta|atres|clan|boing|neox|nova|mega|"
    r"telefe|el trece|tv p[úu]blica|cr[óo]nica|caracol|rcn|señal colombia|win sports|citytv|"
    r"chilevisi[óo]n|tvn|canal 13|24 horas|venevision|venevisi[óo]n|globovision|globovisi[óo]n|"
    r"televen|telesur|vtv|sony cine|dramon|escape perfecto|fatmag[üu]l|todo|"
    r"mundo|vida|amor|coraz[óo]n|historia|misterio|crimen|comedia|terror|acci[óo]n|"
    r"aventura|familia|cocina|viajes|naturaleza|curiosidades|actualidad|el chavo|chespirito|"
    r"aqu[íi]|ahora|mi casa|noche|grjngo|teleonce|acapulco|adn 40|adrenalina pura|"
    r"al salir de clase|ana y los 7|caza y pesca|rom[áa]ntic[oa]|horror|sangre fr[íi]a|amc espanol|"
    r"cinemax|cinecanal|axn|de pelicula|star trek|viaje a las estrellas)\b)",
    re.IGNORECASE,
)

SPANISH_AUDIO_LANG_RE = re.compile(r"^(?:es|spa|esp|lat|es-[a-z0-9]+)$", re.IGNORECASE)
SPANISH_AUDIO_NAME_RE = re.compile(
    r"\b(?:spanish|espa[ñn]ol|castellano|latino|latam|spa|esp)\b",
    re.IGNORECASE,
)
EXT_X_MEDIA_AUDIO_RE = re.compile(r"^#EXT-X-MEDIA:.*TYPE=AUDIO\b(.*)$", re.IGNORECASE)
STREAM_INF_RES_RE = re.compile(r"#EXT-X-STREAM-INF:[^\n]*RESOLUTION=(\d+)x(\d+)", re.IGNORECASE)
STREAM_INF_LINE_RE = re.compile(r"^#EXT-X-STREAM-INF:", re.IGNORECASE | re.MULTILINE)

EXTINF_HEADER_RE = re.compile(r"^#EXTINF:\s*(-?\d+(?:\.\d+)?)(.*)$")
ATTR_RE = re.compile(r'([\w-]+)\s*=\s*(?:"([^"]*)"|\'([^\']*)\')')
LEAKED_ATTR_PREFIX_RE = re.compile(
    r'^.*?\b(?:group-title|tvg-[\w-]+|http-[\w-]+)\s*=\s*["\'][^"\']*["\']\s*,\s*',
    re.IGNORECASE,
)
LEAKED_UA_PREFIX_RE = re.compile(
    r'^.*?(?:(?:like|como)\s+geck[o0]\)|mozilla/\d\.\d|applewebkit/[\d.]+|chrome/[\d.]+|safari/[\d.]+|vlc/[\d.]+|libvlc/[\d.]+)[^,]*,\s*',
    re.IGNORECASE,
)

RAW_RES_AND_STATUS_RE = re.compile(
    r"\s*[\(\[]\s*(?:2160p|1080p|720p|576p|480p|360p|240p|4k|uhd|fhd|hd|sd|"
    r"geo-blocked|geo|not\s*24/7|en\s*espa[ñn]ol\?|us|uk|ca|es|mx|ar|cl|co)\s*[\)\]]",
    re.IGNORECASE,
)
UNSTABLE_TITLE_RE = re.compile(r"\[(?:geo-blocked|not\s*24/7)\]", re.IGNORECASE)
NOISY_LG_SUFFIX_RE = re.compile(r"\?\s*to\s*id\b.*$", re.IGNORECASE)
NORMALIZE_KEY_RE = re.compile(r"(?:\([^)]*\)|\[[^\]]*\])")
RASTER_EXTENSIONS = (".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp")

ADULT_OR_SPAM_RE = re.compile(
    r"\b(?:erotic\w*|sex\w*|porn\w*|xxx|adult\w*|nsfw|desnud\w*|exhibicionist\w*|"
    r"aberracion\w*|softcore|hentai|fetish|playboy|strip\w*|ver .*online gratis|"
    r"descargarl|audiolibro|encartes|podcast|clasificada s|pasion prohibida|"
    r"susana estrada|destape|home movie|mary sue|cómics de la semana|covacheando|"
    r"trailer)\b",
    re.IGNORECASE,
)
CRYPTIC_CODE_TITLE_RE = re.compile(r"^[a-z]{3,10}\d{2,4}$", re.IGNORECASE)

COUNTRY_HINTS = {
    "Venezuela": ["venevision", "venevisión", "globovision", "globovisión", "televen", "telesur", "vtv", "promar", "trv", "tvfanb", "vive tv", "meridiano", "valevision", "123tv", ".ve@"],
    "España": ["rtve", "la 1", "la 2", "24h", "clan", "teledeporte", "antena 3", "lasexta", "la sexta", "telecinco", "cuatro", "neox", "nova", "atres", "telemadrid", "canal sur", "tv3", "eitb", "tvg", "rakuten", "al salir de clase", "ana y los 7", "las reglas del juego", ".es@"],
    "México": ["las estrellas", "televisa", "azteca", "adn 40", "adn noticias", "imagen tv", "multimedios", "milenio", "canal once", "canal 22", "forotv", "tl novelas", "bandamax", "telehit", "distrito comedia", "el chavo", "chespirito", "acapulco shore", ".mx@"],
    "Argentina": ["telefe", "el trece", "eltrece", "todo noticias", "tn ", "c5n", "a24", "américa tv", "america tv", "tv pública", "tv publica", "crónica", "cronica", "tyc", "ciudad magazine", "el nueve", "canal 9", "cine.ar", "(ar)", ".ar@"],
    "Colombia": ["caracol", "rcn", "canal 1", "señal colombia", "senal colombia", "citytv", "win sports", "ntn24", "teleantioquia", "telepacifico", "telecaribe", "canal capital", "cable noticias", "(co)", ".co@"],
    "Chile": ["chilevisión", "chilevision", "chv", "tvn ", "mega ", "canal 13", "13c", "24 horas", "la red", "t13", "ucv", "(cl)", ".cl@"],
    "EE.UU. Latino": ["telemundo", "univision", "univisión", "unimás", "unimas", "galavision", "galavisión", "estrella tv", "estrella news", "canela", "vix", "sony cine", "cinelatino", "cnn en español", "cnn en espanol", "espn deportes", "fox deportes", "tudn", "hitn", ".us@"],
}


def fetch_url(url, extra_headers=None, timeout=10, binary=False):
    headers = dict(DEFAULT_HEADERS)
    if extra_headers:
        headers.update(extra_headers)
    req = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            if resp.info().get("Content-Encoding") == "gzip" or url.endswith(".gz"):
                try:
                    raw = gzip.decompress(raw)
                except Exception:
                    pass
            return raw if binary else raw.decode("utf-8", errors="replace")
    except Exception:
        return None


def slugify(text):
    decomposed = unicodedata.normalize("NFD", text or "")
    ascii_text = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    slug = re.sub(r"[^a-z0-9]+", "-", ascii_text.lower()).strip("-")
    return slug or "item"


def make_stable_channel_id(clean_name, country, tvg_id=""):
    base = slugify(clean_name)
    cslug = slugify(country)
    return f"tv-{base}-{cslug}"


def clean_html_text(text, max_len=280):
    if not text:
        return ""
    if isinstance(text, list):
        text = " ".join(str(x) for x in text)
    cleaned = html.unescape(str(text))
    cleaned = re.sub(r"<[^>]+>", " ", cleaned)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    if len(cleaned) > max_len:
        cleaned = cleaned[: max_len - 1].rstrip() + "…"
    return cleaned


def normalize_category(raw_group, title="", year=None):
    combined = f"{raw_group} {title}".lower()
    for clean_cat, keywords in CATEGORY_RULES:
        if any(kw in combined for kw in keywords):
            return clean_cat
    if year and 1915 <= year <= 1995:
        return "Cine Clásico"
    return "Entretenimiento"


def clean_channel_name(raw_name, strip_res=True):
    name = (raw_name or "").strip()
    if not name:
        return ""
    name = LEAKED_ATTR_PREFIX_RE.sub("", name)
    name = LEAKED_UA_PREFIX_RE.sub("", name)
    name = NOISY_LG_SUFFIX_RE.sub("", name)
    if strip_res:
        name = RAW_RES_AND_STATUS_RE.sub("", name)
        name = re.sub(r"\s+Geo\s*$", "", name, flags=re.IGNORECASE)
    name = re.sub(r"\s+", " ", name).strip(" \t\r\n\"'-")
    if not name or LEAKED_UA_PREFIX_RE.match(name + ",") or "http://" in name.lower() or "https://" in name.lower():
        return ""
    return name


FAST_BELT_LABELS = {
    "Pluto": "Pluto TV",
    "Samsung": "Samsung TV Plus",
    "Plex": "Plex",
    "DistroTV": "DistroTV",
    "Roku": "Roku",
    "Xumo": "Xumo",
    "Runtime": "Runtime",
    "Canela": "Canela",
    "Rakuten": "Rakuten",
    "YouTube Live": "YouTube Live",
}


def infer_country_code(raw_name="", group="", tvg_id="", tvg_country="", url=""):
    tc = (tvg_country or "").strip().upper()
    if tc in HISPANIC_COUNTRY_CODES:
        return tc
    tvg_low = (tvg_id or "").lower()
    m_tvg = re.search(r"\.([a-z]{2})(?:@|$)", tvg_low)
    if m_tvg:
        code = m_tvg.group(1).upper()
        if code in HISPANIC_COUNTRY_CODES:
            return code
    low_raw = f"{raw_name} {group} {url}".lower()
    for pat, code in (
        ("(ve)", "VE"), ("(es)", "ES"), ("-lges", "ES"), ("(mx)", "MX"), ("-lgmx", "MX"),
        ("(ar)", "AR"), ("-lgar", "AR"), ("(co)", "CO"), ("-lgco", "CO"), ("(cl)", "CL"), ("-lgcl", "CL"),
        ("(pe)", "PE"), ("-lgpe", "PE"), ("(ec)", "EC"), ("(uy)", "UY"), ("(py)", "PY"),
        ("(bo)", "BO"), ("(do)", "DO"), ("(cr)", "CR"), ("(pa)", "PA"), ("(pr)", "PR"),
        ("(gt)", "GT"), ("(hn)", "HN"), ("(sv)", "SV"), ("(ni)", "NI"), ("(cu)", "CU"),
        ("(gq)", "GQ"), ("(us)", "US"), ("-lg-us-", "US"),
    ):
        if pat in low_raw:
            return code
    return ""


def infer_country(default_country, raw_name, group="", tvg_id="", tvg_country="", url=""):
    code = infer_country_code(raw_name, group, tvg_id, tvg_country, url)
    if code in HISPANIC_COUNTRY_CODES:
        mapped = HISPANIC_COUNTRY_CODES[code]
        if mapped != "Otros" or default_country == "Otros":
            return mapped

    low_raw = f"{raw_name} {group} {tvg_id} {url}".lower()
    if any(k in low_raw for k in ("paraguay", "bolivia", "uruguay", "ecuador", "peru", "perú", "puerto rico", "costa rica", "panama", "panamá", "honduras", "guatemala", "el salvador", "nicaragua", "dominicana", "cubavision", "equatorial guinea")):
        if default_country == "Otros":
            return "Otros"
        # Evita falsos positivos como 'A24 Paraguay' cayendo en Argentina
        if not any(tag in low_raw for tag in ("(ar)", "(es)", "(mx)", "(co)", "(cl)", "(ve)")):
            return "Otros"

    for country, hints in COUNTRY_HINTS.items():
        if any(h in low_raw for h in hints):
            return country

    if default_country in PAISES and default_country != "Otros":
        return default_country

    return "Otros"


def infer_belt(source, country, country_code="", raw_name="", tvg_id="", url=""):
    if source in FAST_BELT_LABELS:
        return FAST_BELT_LABELS[source]

    blob = f"{raw_name} {tvg_id} {url}".lower()
    cc = (country_code or "").upper()

    if cc == "BO" or any(k in blob for k in ("bolivia", "bolivision", "unitel", "red uno", "atb ", "abya yala", "rtp bolivia", "cadena a", "gigavision", "xto tv", ".bo@")):
        return "Tupac Katari"

    if country == "Argentina" or cc in ("AR", "UY", "PY") or any(k in blob for k in ("argentin", "uruguay", "paraguay", "telefe", "eltrece", "el trece", "todo noticias", "c5n", "canal 26", "tyc ", "montevideo", "telefuturo", ".ar@", ".uy@", ".py@")):
        return "ARSAT"

    if source == "TDT" or country == "España" or cc in ("ES", "GQ") or any(k in blob for k in ("rtve", "antena 3", "lasexta", "telecinco", "cuatro", "canal sur", "telemadrid", "eitb", "tv3", "aragon tv", "hispantv", "dw espanol", "dw español", "euronews", "france 24", ".es@", ".gq@")):
        return "Hispasat/Astra"

    if country == "EE.UU. Latino" or cc in ("US", "PR") or any(k in blob for k in ("univision", "telemundo", "unimas", "galavision", "estrella tv", "wipr", "wapa", "hitn", "3abn", "enlace", "ewtn", "esperanza tv", "vme", ".us@", ".pr@")):
        return "Galaxy 19"

    return "Eutelsat"


def infer_source(default_source, name, url=""):
    low_url = (url or "").lower()
    low_name = (name or "").lower()
    if "youtube.com/" in low_url or default_source == "YouTube Live":
        return "YouTube Live"
    if "jmp2.uk/stvp-" in low_url or "tvpnlogo" in low_url or "samsung" in low_url:
        return "Samsung"
    if "jmp2.uk/plu-" in low_url or "pluto.tv" in low_url or "service-channels.clusters.pluto.tv" in low_url:
        return "Pluto"
    if "plex.tv" in low_url or default_source == "Plex":
        return "Plex"
    if "jmp2.uk/rok-" in low_url or default_source == "Roku":
        return "Roku"
    if "xumo" in low_url or default_source == "Xumo":
        return "Xumo"
    if "distro" in low_url or default_source == "DistroTV":
        return "DistroTV"
    if "canela" in low_url or "canela" in low_name:
        return "Canela"
    if "rakuten" in low_url or "rakuten" in low_name:
        return "Rakuten"
    if "runtime" in low_url or "runtime" in low_name or default_source == "Runtime":
        return "Runtime"
    if "pluto tv" in low_name or "pluto.tv" in low_name:
        return "Pluto"
    if "samsung" in low_name:
        return "Samsung"
    if default_source == "TDT" or "tdtchannels" in low_url:
        return "TDT"
    return default_source if default_source in ("Pluto", "Samsung", "Plex", "DistroTV", "Roku", "Xumo", "Runtime", "Canela", "Rakuten", "TDT", "FTA", "YouTube Live") else "FTA"


def is_spanish_candidate(name, group="", tvg_id="", tvg_lang="", tvg_country="", mixed_lang=False, free_tv_filter=False, country="Otros", url=""):
    name_low = name.lower().strip()
    if not name_low:
        return False

    if free_tv_filter:
        tc = (tvg_country or "").strip().upper()
        if tc:
            if tc not in HISPANIC_COUNTRY_CODES:
                return False
            if tc == "US" and not POSITIVE_SPANISH_RE.search(name):
                return False
        elif not POSITIVE_SPANISH_RE.search(name):
            return False

    if any(name_low.startswith(pfx) for pfx in NON_SPANISH_CHANNEL_PREFIXES):
        return False

    if re.search(r"stvp-(?:ca|gb|uk|de|fr|it|at|ch|in|kr|au|nz)\b|-lg-(?:ca|gb|uk|de|fr|it|at|ch|in|kr|au|nz)-", (url or "").lower()):
        if not POSITIVE_SPANISH_RE.search(name):
            return False

    if NON_SPANISH_TVG_SUFFIX_RE.search(tvg_id or "") or NON_SPANISH_TVG_AT_RE.search(tvg_id or ""):
        return False

    lang_low = (tvg_lang or "").lower().strip()
    if lang_low and not any(k in lang_low for k in ("spa", "es", "esp", "lat", "spanish", "español", "espanol", "castellano")):
        if any(k in lang_low for k in ("eng", "en", "por", "pt", "est", "fre", "fr", "ger", "de", "ita", "it", "rus", "ara", "kor", "jpn", "hin", "tur")):
            return False

    combined = f"{name} {group} {tvg_id}".strip()
    if NON_SPANISH_TAG_RE.search(combined):
        if not re.search(r"\b(?:espa[ñn]ol|espanol|spanish|latino|castellano)\b", combined, re.IGNORECASE):
            return False

    if any(reg in name_low for reg in ("austria", "germany", "france", "italy", "uk ", " uk", "finland", "sweden", "norway", "denmark", "brazil", "brasil", "portugal", "estonia", "hausa", "yoruba", "nova scotia")):
        return False

    if mixed_lang:
        if "rakuten" in name_low or "canela" in name_low or "runtime" in name_low:
            if re.search(r"\((?:es|mx|ar|cl|co|ve|pe|ec|uy|py|bo)\)|-lg(?:es|mx|ar|cl|co|pe)\b", f"{name} {url}", re.IGNORECASE) or POSITIVE_SPANISH_RE.search(name):
                return True
            if "canela" in name_low and "(us)" in name_low:
                return True
            return False
        if POSITIVE_SPANISH_RE.search(name):
            return True
        if country == "EE.UU. Latino" and re.search(r"\b(?:cine|latino|español|espanol|estrella|telemundo|univision|canela|novela|unim[áa]s)\b", name, re.IGNORECASE):
            return True
        if lang_low and any(k in lang_low for k in ("spa", "es", "spanish", "español")):
            return True
        return False

    return True


def parse_extinf_line(line):
    if not EXTINF_HEADER_RE.match(line):
        return None
    in_quote = None
    escaped = False
    split_idx = -1
    for idx, ch in enumerate(line):
        if escaped:
            escaped = False
            continue
        if ch == "\\" and in_quote is not None:
            escaped = True
            continue
        if ch in ('"', "'"):
            if in_quote is None:
                in_quote = ch
            elif in_quote == ch:
                in_quote = None
        elif ch == "," and in_quote is None:
            split_idx = idx
            break

    if split_idx == -1:
        last_comma = line.rfind(",")
        if last_comma == -1:
            return None
        meta_part, raw_title = line[:last_comma], line[last_comma + 1:]
    else:
        meta_part, raw_title = line[:split_idx], line[split_idx + 1:]

    attrs = {
        key.lower(): (dq_val if dq_val != "" else sq_val)
        for key, dq_val, sq_val in ATTR_RE.findall(meta_part)
    }
    return raw_title.strip(), attrs


def extract_pluto_live():
    channels = []
    seen_pluto_ids = set()

    for reg, cfg in PLUTO_REGIONS.items():
        print(f"  -> Pluto TV API ({reg}) -> {cfg['country']}...")
        cid = str(uuid.uuid4())
        boot_url = (
            f"https://boot.pluto.tv/v4/start?appName=web&appVersion=8.0.0"
            f"&deviceVersion=120.0.0&deviceModel=web&deviceMake=chrome&deviceType=web"
            f"&clientID={cid}&clientModelNumber=1.0.0&serverSideAds=false"
            f"&constraints=&drmCapabilities=widevine%3AL3"
        )
        boot_raw = fetch_url(boot_url, extra_headers={"X-Forwarded-For": cfg["ip"]}, timeout=8)
        if not boot_raw:
            continue
        try:
            bdata = json.loads(boot_raw)
            token = bdata.get("sessionToken", "")
            ch_server = bdata.get("servers", {}).get("channels", "https://service-channels.clusters.pluto.tv")
            if not token:
                continue
            headers = {"Authorization": f"Bearer {token}", "X-Forwarded-For": cfg["ip"]}

            cat_names = {}
            cat_raw = fetch_url(f"{ch_server}/v2/guide/categories?offset=0&limit=100", headers, timeout=8)
            if cat_raw:
                for c in json.loads(cat_raw).get("data", []):
                    cid_key = c.get("id") or c.get("_id")
                    if cid_key:
                        cat_names[cid_key] = c.get("name", "")

            ch_raw = fetch_url(f"{ch_server}/v2/guide/channels?offset=0&limit=500", headers, timeout=10)
            if not ch_raw:
                continue

            for ch in json.loads(ch_raw).get("data", []):
                ch_id = ch.get("id") or ch.get("_id")
                name = clean_channel_name(ch.get("name", ""))
                if not ch_id or not name or ch_id in seen_pluto_ids:
                    continue

                raw_cat = ch.get("category", "")
                if not raw_cat:
                    cat_ids = ch.get("categoryIDs") or []
                    raw_cat = " ".join(cat_names.get(cid_k, "") for cid_k in cat_ids)

                if not is_spanish_candidate(name, raw_cat, mixed_lang=cfg["mixed_lang"], country=cfg["country"]):
                    continue

                seen_pluto_ids.add(ch_id)
                logo = next(
                    (i.get("url", "") for i in ch.get("images", []) if "colorlogo" in i.get("type", "").lower() or "logo" in i.get("type", "").lower()),
                    "",
                )
                country = cfg["country"]
                channels.append({
                    "id": make_stable_channel_id(name, country, ch_id),
                    "tvg_id": ch_id,
                    "name": name,
                    "cat": normalize_category(raw_cat, name),
                    "country": country,
                    "country_code": reg.upper(),
                    "origin": country,
                    "logo": logo,
                    "url": f"https://jmp2.uk/plu-{ch_id}.m3u8",
                    "source": "Pluto",
                    "provider": "Pluto",
                    "belt": "Pluto TV",
                    "pluto_id": ch_id,
                    "pluto_region": reg,
                })
        except Exception:
            continue
    return channels


def extract_samsung_tv_plus():
    channels = []
    raw_bytes = fetch_url(SAMSUNG_CHANNELS_JSON_URL, timeout=12, binary=True)
    if not raw_bytes:
        return channels
    try:
        data = json.loads(raw_bytes.decode("utf-8", errors="replace"))
    except Exception:
        return channels

    regions = data.get("regions", {})
    for reg_code, country, mixed_lang in (("es", "España", False), ("mx", "México", False), ("us", "EE.UU. Latino", True), ("ca", "Otros", True)):
        reg_chs = regions.get(reg_code, {}).get("channels", {})
        if not reg_chs:
            continue
        print(f"  -> Samsung TV Plus ({reg_code}): {len(reg_chs)} candidatos...")
        for ch_id, meta in reg_chs.items():
            if meta.get("license_url"):
                continue
            name = clean_channel_name(meta.get("name", ""))
            group = str(meta.get("group", ""))
            if not name:
                continue
            url = f"https://jmp2.uk/stvp-{ch_id}"
            if not is_spanish_candidate(name, group, mixed_lang=mixed_lang, country=country, url=url):
                continue

            source = infer_source("Samsung", name, url)
            channels.append({
                "id": make_stable_channel_id(name, country, ch_id),
                "tvg_id": ch_id,
                "name": name,
                "cat": normalize_category(group, name),
                "country": country,
                "country_code": reg_code.upper(),
                "origin": country,
                "logo": str(meta.get("logo", "")).strip(),
                "url": url,
                "source": source,
                "provider": source,
                "belt": infer_belt(source, country, reg_code.upper(), name, ch_id, url),
            })
    return channels


def parse_m3u_sources():
    channels = []
    seen_urls = set()
    seen_pluto_ids = set()

    for src in M3U_SOURCES:
        print(f"  -> Descargando {src['source']} ({src['country']}): {src['url'].rsplit('/', 1)[-1]}...")
        raw = fetch_url(src["url"], timeout=8)
        if not raw or "#EXTM3U" not in raw[:512]:
            continue
        cur = None
        for line in raw.splitlines():
            line = line.strip()
            if not line:
                continue
            if line.startswith("#EXTINF:"):
                parsed = parse_extinf_line(line)
                if parsed:
                    raw_title, attrs = parsed
                    if UNSTABLE_TITLE_RE.search(raw_title):
                        cur = None
                        continue
                    cur = {
                        "raw_title": raw_title,
                        "name": clean_channel_name(raw_title),
                        "logo": attrs.get("tvg-logo", "").strip(),
                        "group": attrs.get("group-title", "").strip(),
                        "tvg_id": attrs.get("tvg-id", "").strip(),
                        "tvg_lang": attrs.get("tvg-language", "").strip(),
                        "tvg_country": attrs.get("tvg-country", "").strip(),
                        "channel_id": attrs.get("channel-id", "").strip(),
                    }
                    if not cur["name"]:
                        cur = None
                else:
                    cur = None
            elif not line.startswith("#"):
                if cur and (
                    ".m3u8" in line.lower()
                    or "jmp2.uk/" in line.lower()
                    or "epg.provider.plex.tv/" in line.lower()
                ) and line not in seen_urls:
                    country_code = infer_country_code(
                        cur["raw_title"],
                        cur["group"],
                        cur["tvg_id"],
                        cur["tvg_country"],
                        line,
                    )
                    country = infer_country(
                        src["country"],
                        cur["raw_title"],
                        cur["group"],
                        cur["tvg_id"],
                        cur["tvg_country"],
                        line,
                    )
                    if not is_spanish_candidate(
                        cur["raw_title"],
                        cur["group"],
                        cur["tvg_id"],
                        cur["tvg_lang"],
                        cur["tvg_country"],
                        mixed_lang=src["mixed_lang"],
                        free_tv_filter=src.get("free_tv_filter", False),
                        country=country,
                        url=line,
                    ):
                        cur = None
                        continue

                    pluto_id = ""
                    m_plu = re.search(r"jmp2\.uk/plu-([a-f0-9]{20,})\.m3u8", line, re.IGNORECASE)
                    if m_plu:
                        pluto_id = m_plu.group(1)
                    elif cur["channel_id"] and src["source"] == "Pluto":
                        pluto_id = cur["channel_id"]

                    if pluto_id and pluto_id in seen_pluto_ids:
                        cur = None
                        continue
                    if pluto_id:
                        seen_pluto_ids.add(pluto_id)

                    seen_urls.add(line)
                    source = infer_source(src["source"], cur["name"], line)
                    tvg_id = cur["tvg_id"] or cur["channel_id"] or pluto_id
                    entry = {
                        "id": make_stable_channel_id(cur["name"], country, tvg_id),
                        "tvg_id": tvg_id,
                        "name": cur["name"],
                        "cat": normalize_category(cur["group"], cur["name"]),
                        "country": country,
                        "country_code": country_code,
                        "origin": country,
                        "logo": cur["logo"],
                        "url": line,
                        "source": source,
                        "provider": source,
                        "belt": infer_belt(source, country, country_code, cur["raw_title"], tvg_id, line),
                    }
                    if pluto_id:
                        entry["pluto_id"] = pluto_id
                    channels.append(entry)
                cur = None
    return channels


# ======================== AUDITORÍA Y RESCATE DE CANALES v1.0 ========================

def load_v1_baseline_channels():
    """Extrae la lista original v1.0 desde el commit raíz en Git (a89756d)."""
    candidates = []
    try:
        root_commit = subprocess.check_output(
            ["git", "rev-list", "--max-parents=0", "HEAD"],
            cwd=BASE_DIR,
            stderr=subprocess.DEVNULL,
        ).decode().strip().splitlines()[0]

        for rel_path in ("dist/live_es.json", "dist/live_es_curated.json", "app/src/main/assets/live_es_curated.json"):
            try:
                raw = subprocess.check_output(
                    ["git", "show", f"{root_commit}:{rel_path}"],
                    cwd=BASE_DIR,
                    stderr=subprocess.DEVNULL,
                ).decode("utf-8", errors="replace")
                data = json.loads(raw)
                candidates.extend(data.get("channels", []))
            except Exception:
                continue
    except Exception:
        pass
    return candidates


def prepare_v1_missing_candidates(v1_raw_channels, existing_channels):
    """Compara v1.0 contra v2.1 y aísla los canales v1.0 faltantes para rescate tolerante."""
    existing_urls = {c["url"] for c in existing_channels}
    existing_keys = {(slugify(c["name"]), c["country"]) for c in existing_channels}
    existing_names = {slugify(c["name"]) for c in existing_channels}

    missing = []
    seen_urls = set()
    for ch in v1_raw_channels:
        url = (ch.get("url") or "").strip()
        if not url or url in existing_urls or url in seen_urls:
            continue
        if "workers.dev" in url:
            continue  # URL placeholder muerta de v1.0 sin worker desplegado

        raw_name = ch.get("name", "")
        name = clean_channel_name(raw_name)
        if not name:
            continue

        # Evitar canales claramente ingleses/extranjeros de listas globales
        if NON_SPANISH_TAG_RE.search(raw_name) and not POSITIVE_SPANISH_RE.search(name):
            continue
        if "(united states)" in raw_name.lower() and not POSITIVE_SPANISH_RE.search(name):
            continue

        country_code = infer_country_code(raw_name, ch.get("cat", ""), "", "", url)
        country = infer_country("Otros", raw_name, ch.get("cat", ""), "", "", url)
        nslug = slugify(name)
        if (nslug, country) in existing_keys or nslug in existing_names:
            continue

        seen_urls.add(url)
        cat = normalize_category(ch.get("cat", ""), name)
        source = infer_source("FTA", name, url)
        missing.append({
            "id": make_stable_channel_id(name, country),
            "tvg_id": "",
            "name": name,
            "cat": cat,
            "country": country,
            "country_code": country_code,
            "origin": country,
            "logo": (ch.get("logo") or "").strip(),
            "url": url,
            "source": source,
            "provider": source,
            "belt": infer_belt(source, country, country_code, raw_name, "", url),
            "protected_v1": True,
        })
    return missing


def _is_http_url(url):
    if not url:
        return False
    parsed = urllib.parse.urlparse(url)
    return parsed.scheme in ("http", "https") and bool(parsed.netloc)


def _is_svg_url(url):
    path = urllib.parse.urlparse(url).path.lower()
    return path.endswith(".svg") or path.endswith(".svgz")


def _validate_m3u8_spanish_audio(text, allow_multi_audio=False):
    audio_lines = []
    for line in text.splitlines():
        m = EXT_X_MEDIA_AUDIO_RE.match(line.strip())
        if m:
            audio_lines.append(m.group(1))
    if not audio_lines:
        return True, False
    if allow_multi_audio:
        return True, True  # Rescate v1.0 multipista permitido

    has_declared_language = False
    for attr_str in audio_lines:
        attrs = {
            k.lower(): (dq if dq != "" else sq)
            for k, dq, sq in ATTR_RE.findall(attr_str)
        }
        lang = attrs.get("language", "").strip()
        name = attrs.get("name", "").strip()
        if lang:
            has_declared_language = True
        if SPANISH_AUDIO_LANG_RE.match(lang) or SPANISH_AUDIO_NAME_RE.search(name):
            return True, True

    if has_declared_language:
        return False, False
    return True, False


def _extract_resolution_and_abr(text):
    stream_inf_count = len(STREAM_INF_LINE_RE.findall(text))
    abr = stream_inf_count >= 2
    max_height = 0
    max_width = 0

    for w_str, h_str in STREAM_INF_RES_RE.findall(text):
        try:
            w, h = int(w_str), int(h_str)
            if h > max_height:
                max_height = h
            if w > max_width:
                max_width = w
        except ValueError:
            pass

    if max_height >= 2160 or max_width >= 3840:
        res = "2160p"
    elif max_height >= 1080 or max_width >= 1920:
        res = "1080p"
    elif max_height >= 720 or max_width >= 1280:
        res = "720p"
    elif max_height >= 576:
        res = "576p"
    elif max_height >= 480:
        res = "480p"
    elif max_height > 0:
        res = "360p"
    else:
        res = "Auto"

    return res, abr


def _evaluate_hls_payload(status, chunk_bytes, allow_multi_audio=False):
    if status >= 400:
        return False, "http_error", False, False, "Auto", False
    text = chunk_bytes.decode("utf-8", errors="ignore")
    if "#EXTM3U" not in text[:1024]:
        return False, "invalid_playlist", False, False, "Auto", False
    audio_ok, has_spa_audio = _validate_m3u8_spanish_audio(text, allow_multi_audio=allow_multi_audio)
    if not audio_ok:
        return False, "non_spanish_audio", False, False, "Auto", False
    has_entries = "#EXT-X-STREAM-INF" in text or "#EXTINF:" in text
    res, abr = _extract_resolution_and_abr(text)
    return True, "ok", has_entries, has_spa_audio, res, abr


def _evaluate_logo_response(url, status, headers):
    if status == 429:
        return "rate_limited"
    if status >= 400:
        return "broken"
    ct = (headers.get("Content-Type") or "").lower()
    if "svg" in ct or "text/html" in ct:
        return "broken"
    content_length = headers.get("Content-Length")
    if content_length:
        try:
            size = int(content_length)
            if size <= 0 or size > MAX_LOGO_BYTES:
                return "broken"
        except ValueError:
            pass
    if "image/" in ct:
        return "valid"
    path = urllib.parse.urlparse(url).path.lower()
    if (not ct or "octet-stream" in ct) and path.endswith(RASTER_EXTENSIONS):
        return "valid"
    return "broken"


async def _validate_async(channels, candidate_logos, timeout_sec, retries=0, allow_multi_audio=False):
    stream_global_sem = asyncio.Semaphore(MAX_STREAM_CONCURRENCY)
    logo_global_sem = asyncio.Semaphore(MAX_LOGO_CONCURRENCY)
    host_sems = {}

    def get_host_sem(url, limit):
        host = urllib.parse.urlparse(url).netloc.lower()
        key = (host, limit)
        if key not in host_sems:
            eff_limit = 2 if "wikimedia.org" in host else limit
            host_sems[key] = asyncio.Semaphore(eff_limit)
        return host_sems[key]

    timeout = aiohttp.ClientTimeout(total=timeout_sec)
    connector = aiohttp.TCPConnector(limit=MAX_STREAM_CONCURRENCY)

    async def probe_stream(session, ch):
        url = ch.get("url", "")
        if not _is_http_url(url):
            return False, "invalid_url", 0, False, False, "Auto", False

        last_result = (False, "connection_error", 0, False, False, "Auto", False)
        for attempt in range(retries + 1):
            async with stream_global_sem, get_host_sem(url, MAX_PER_HOST_STREAM):
                t0 = time.monotonic()
                try:
                    async with session.get(url, allow_redirects=True) as resp:
                        chunk = await resp.content.read(STREAM_READ_BYTES)
                        latency_ms = int((time.monotonic() - t0) * 1000)
                        ok, reason, has_entries, has_spa_audio, res, abr = _evaluate_hls_payload(
                            resp.status, chunk, allow_multi_audio=allow_multi_audio
                        )
                        last_result = (ok, reason, latency_ms, has_entries, has_spa_audio, res, abr)
                        if ok or reason in ("non_spanish_audio", "invalid_playlist"):
                            return last_result
                except asyncio.TimeoutError:
                    last_result = (False, "timeout", int(timeout_sec * 1000), False, False, "Auto", False)
                except Exception:
                    last_result = (False, "connection_error", 0, False, False, "Auto", False)
            if attempt < retries:
                await asyncio.sleep(0.2)
        return last_result

    async def probe_logo(session, url):
        async with logo_global_sem, get_host_sem(url, MAX_PER_HOST_LOGO):
            try:
                async with session.head(url, allow_redirects=True) as resp:
                    if resp.status not in (403, 405, 501):
                        return url, _evaluate_logo_response(url, resp.status, resp.headers)
            except asyncio.TimeoutError:
                return url, "timeout"
            except Exception:
                pass
            try:
                async with session.get(url, allow_redirects=True, headers={"Range": "bytes=0-511"}) as resp:
                    return url, _evaluate_logo_response(url, resp.status, resp.headers)
            except asyncio.TimeoutError:
                return url, "timeout"
            except Exception:
                return url, "broken"

    async with aiohttp.ClientSession(timeout=timeout, connector=connector, headers=DEFAULT_HEADERS) as session:
        stream_results = await asyncio.gather(*(probe_stream(session, ch) for ch in channels))
        ok_logo_urls = sorted({
            ch["logo"]
            for ch, (ok, _, _, _, _, _, _) in zip(channels, stream_results)
            if ok and ch.get("logo") in candidate_logos
        })
        logo_results = await asyncio.gather(*(probe_logo(session, u) for u in ok_logo_urls))

    return stream_results, dict(logo_results)


def validate_and_clean_channels(channels, timeout_sec=VALIDATION_TIMEOUT_SEC, retries=0, allow_multi_audio=False):
    candidate_logos = {
        ch["logo"]
        for ch in channels
        if _is_http_url(ch.get("logo", "")) and not _is_svg_url(ch.get("logo", ""))
    }

    if aiohttp is not None:
        stream_results, logo_statuses = asyncio.run(
            _validate_async(channels, candidate_logos, timeout_sec, retries=retries, allow_multi_audio=allow_multi_audio)
        )
    else:
        stream_results, logo_statuses = [], {}

    stats = defaultdict(int)
    stats["processed"] = len(channels)
    clean_channels = []
    dead_channels = []
    stream_meta = {}

    for ch, (ok, reason, latency_ms, has_entries, has_spa_audio, res, abr) in zip(channels, stream_results):
        if not ok:
            stats[f"dropped_{reason}"] += 1
            dead_channels.append({"name": ch["name"], "url": ch["url"], "reason": reason})
            continue

        logo = ch.get("logo", "")
        if logo:
            if not _is_http_url(logo) or _is_svg_url(logo) or logo_statuses.get(logo) == "broken":
                logo = ""

        cleaned = {
            "id": ch["id"],
            "tvg_id": ch.get("tvg_id", ""),
            "name": ch["name"],
            "cat": ch["cat"],
            "country": ch["country"],
            "origin": ch["origin"],
            "source": ch["source"],
            "provider": ch["source"],
            "belt": ch.get("belt") or infer_belt(ch["source"], ch["country"], ch.get("country_code", ""), ch["name"], ch.get("tvg_id", ""), ch["url"]),
            "res": res,
            "abr": abr,
            "logo": logo,
            "url": ch["url"],
            "backup_urls": [],
        }
        if ch.get("pluto_id"):
            cleaned["pluto_id"] = ch["pluto_id"]
        if ch.get("pluto_region"):
            cleaned["pluto_region"] = ch["pluto_region"]
        if ch.get("protected_v1"):
            cleaned["protected_v1"] = True

        clean_channels.append(cleaned)
        stream_meta[ch["id"] + "|" + ch["url"]] = {
            "latency_ms": latency_ms,
            "has_entries": has_entries,
            "has_spa_audio": has_spa_audio,
            "res": res,
            "abr": abr,
        }
        stats["valid"] += 1

    valid_logos = {url for url, st in logo_statuses.items() if st == "valid"}
    stats["logos_checked"] = len(logo_statuses)
    stats["logos_valid"] = len(valid_logos)
    return clean_channels, dead_channels, stream_meta, valid_logos, dict(stats)


RES_SCORE = {"2160p": 24, "1080p": 20, "720p": 14, "576p": 8, "480p": 6, "360p": 3, "Auto": 0}
RES_RANK = {"2160p": 6, "1080p": 5, "720p": 4, "576p": 3, "480p": 2, "360p": 1, "Auto": 0}


def _stream_quality_key(ch, meta):
    res = ch.get("res") or meta.get("res", "Auto")
    abr = 1 if (ch.get("abr") or meta.get("abr", False)) else 0
    is_https = 1 if ch.get("url", "").startswith("https://") else 0
    has_spa = 1 if meta.get("has_spa_audio") else 0
    lat = meta.get("latency_ms", 9999)
    return (-RES_RANK.get(res, 0), -abr, -is_https, -has_spa, lat)


def build_youtube_live_channels(existing_channels):
    """Genera los 12 canales oficiales de YouTube Live sin descartarlos en Cloud Shell."""
    logo_by_slug = {}
    tvg_by_slug = {}
    for ch in existing_channels:
        sl = slugify(ch["name"])
        if ch.get("logo") and sl not in logo_by_slug:
            logo_by_slug[sl] = ch["logo"]
        if ch.get("tvg_id") and sl not in tvg_by_slug:
            tvg_by_slug[sl] = ch["tvg_id"]

    def fetch_yt_avatar(cid):
        html_raw = fetch_url(f"https://www.youtube.com/channel/{cid}", timeout=5)
        if not html_raw:
            return ""
        m = re.search(r'<meta\s+property="og:image"\s+content="([^"]+)"', html_raw)
        if m:
            u = html.unescape(m.group(1)).strip()
            if _is_http_url(u) and not _is_svg_url(u):
                return u
        return ""

    yt_channels = []
    with ThreadPoolExecutor(max_workers=6) as pool:
        fetched_avatars = list(pool.map(fetch_yt_avatar, [item["yt_channel_id"] for item in YOUTUBE_LIVE_CHANNELS]))

    for item, avatar in zip(YOUTUBE_LIVE_CHANNELS, fetched_avatars):
        name = item["name"]
        cid = item["yt_channel_id"]
        country = item["country"]
        sl = slugify(name)
        logo = avatar or logo_by_slug.get(sl, "")
        yt_channels.append({
            "id": f"yt-{sl}",
            "tvg_id": tvg_by_slug.get(sl, ""),
            "name": name,
            "cat": item["cat"],
            "country": country,
            "origin": country,
            "source": "YouTube Live",
            "provider": "YouTube Live",
            "belt": "YouTube Live",
            "res": "1080p",
            "abr": True,
            "logo": logo,
            "url": f"https://www.youtube.com/channel/{cid}/live",
            "stream_type": "youtube_live",
            "yt_channel_id": cid,
            "backup_urls": [],
        })
    return yt_channels


def deduplicate_channels_with_backups(clean_channels, stream_meta, valid_logos):
    """
    Deduplicación inteligente sin filas duplicadas:
    - Agrupa streams vivos del mismo canal (incluyendo colapso seguro de 'Otros' hacia país único).
    - Ordena por resolución (2160p>1080p>720p>576p>480p>360p>Auto, priorizando abr=true y HTTPS).
    - Deja el mejor stream en 'url' y guarda hasta 3 respaldos en 'backup_urls': [{'url','res','source'}].
    """
    specific_countries_by_slug = defaultdict(set)
    for ch in clean_channels:
        if ch["country"] != "Otros":
            specific_countries_by_slug[slugify(ch["name"])].add(ch["country"])

    grouped = defaultdict(list)
    for ch in clean_channels:
        sl = slugify(ch["name"])
        target_id = ch["id"]
        if ch["country"] == "Otros" and len(specific_countries_by_slug.get(sl, set())) == 1:
            only_country = next(iter(specific_countries_by_slug[sl]))
            if ch["source"] not in ("Pluto", "Samsung", "Plex"):
                target_id = make_stable_channel_id(ch["name"], only_country)
        grouped[target_id].append(ch)

    deduped = []
    for gid, items in grouped.items():
        # Deduplicar por URL exacta conservando el candidato mejor puntuado
        by_url = {}
        for ch in items:
            u = ch["url"]
            meta = stream_meta.get(ch["id"] + "|" + u, {})
            key = _stream_quality_key(ch, meta)
            prev = by_url.get(u)
            if prev is None or key < prev[0]:
                by_url[u] = (key, ch, meta)

        ranked_streams = sorted(by_url.values(), key=lambda x: x[0])
        _, best, best_meta = ranked_streams[0]
        primary = dict(best)
        primary["id"] = gid
        if best_meta:
            stream_meta[gid + "|" + primary["url"]] = best_meta

        # Conservar mejor logo, tvg_id, pluto_id, pluto_region y protected_v1 del grupo
        if not primary.get("logo") or primary["logo"] not in valid_logos:
            best_logo = next((c["logo"] for _, c, _ in ranked_streams if c.get("logo") in valid_logos), "")
            if not best_logo:
                best_logo = next((c["logo"] for _, c, _ in ranked_streams if c.get("logo")), "")
            if best_logo:
                primary["logo"] = best_logo
        if not primary.get("tvg_id"):
            primary["tvg_id"] = next((c["tvg_id"] for _, c, _ in ranked_streams if c.get("tvg_id")), "")
        if not primary.get("pluto_id"):
            plu_cand = next((c for _, c, _ in ranked_streams if c.get("pluto_id")), None)
            if plu_cand:
                primary["pluto_id"] = plu_cand["pluto_id"]
                if plu_cand.get("pluto_region"):
                    primary["pluto_region"] = plu_cand["pluto_region"]
        if any(c.get("protected_v1") for _, c, _ in ranked_streams):
            primary["protected_v1"] = True

        backups = []
        for _, cand, _ in ranked_streams[1:4]:
            if cand["url"] != primary["url"]:
                backups.append({
                    "url": cand["url"],
                    "res": cand.get("res", "Auto"),
                    "source": cand.get("source", "FTA"),
                })
        primary["backup_urls"] = backups
        deduped.append(primary)

    # Integrar los 12 canales oficiales YouTube Live sin duplicar filas si coincide el nombre/país
    yt_channels = build_youtube_live_channels(deduped)
    by_slug_idx = defaultdict(list)
    for idx, ch in enumerate(deduped):
        by_slug_idx[slugify(ch["name"])].append(idx)

    indices_to_remove = set()
    for yt in yt_channels:
        sl = slugify(yt["name"])
        matched_indices = [
            i for i in by_slug_idx.get(sl, [])
            if yt["country"] == "Otros" or deduped[i]["country"] in (yt["country"], "Otros")
        ]
        if matched_indices:
            existing = deduped[matched_indices[0]]
            backups = [{"url": existing["url"], "res": existing.get("res", "Auto"), "source": existing.get("source", "FTA")}]
            for b in existing.get("backup_urls", []):
                if len(backups) < 3 and b["url"] != existing["url"]:
                    backups.append(b)
            yt["backup_urls"] = backups[:3]
            if not yt.get("logo") and existing.get("logo"):
                yt["logo"] = existing["logo"]
            if not yt.get("tvg_id") and existing.get("tvg_id"):
                yt["tvg_id"] = existing["tvg_id"]
            if existing.get("protected_v1"):
                yt["protected_v1"] = True
            indices_to_remove.update(matched_indices)

    final_list = [ch for idx, ch in enumerate(deduped) if idx not in indices_to_remove]
    final_list.extend(yt_channels)
    return final_list


def _score_channel(ch, meta):
    score = 0
    url = ch["url"]
    source = ch.get("source", "")
    if ch.get("stream_type") == "youtube_live":
        score += 120
    if ch.get("protected_v1"):
        score += 45  # Prioridad protegida para canales rescatados de la v1.0
    if url.startswith("https://"):
        score += 30
    if "jmp2.uk/" in url or "i.mjh.nz/" in url:
        score += 25
    elif source in ("Plex", "DistroTV", "Roku", "Xumo", "Runtime", "Canela", "Rakuten", "TDT"):
        score += 22
    if meta.get("has_entries"):
        score += 18
    if meta.get("has_spa_audio"):
        score += 20
    if ch.get("abr") or meta.get("abr"):
        score += 10
    score += RES_SCORE.get(ch.get("res") or meta.get("res", "Auto"), 0)
    score += min(15, 5 * len(ch.get("backup_urls", [])))
    if ch["logo"].startswith("https://"):
        score += 15
    if ch["cat"] == "Cine Clásico":
        score += 14
    elif ch["cat"] == "Cine":
        score += 12
    elif ch["cat"] in CATEGORIAS:
        score += 8

    latency_ms = meta.get("latency_ms", int(VALIDATION_TIMEOUT_SEC * 1000))
    score += max(0, 30 - int(latency_ms / 100))
    return score


def build_curated_channels(deduped_channels, stream_meta, valid_logos, max_channels=CURATED_MAX_CHANNELS):
    scored = []
    for ch in deduped_channels:
        meta = stream_meta.get(ch["id"] + "|" + ch["url"], {})
        score = _score_channel(ch, meta)
        if ch.get("logo") in valid_logos:
            score += 18
        scored.append((score, meta.get("latency_ms", 9999), ch))

    ranked = sorted(scored, key=lambda item: (-item[0], item[1], item[2]["name"].lower()))
    if len(ranked) <= max_channels:
        return [item[2] for item in ranked]

    by_country = defaultdict(list)
    by_source = defaultdict(list)
    for item in ranked:
        by_country[item[2]["country"]].append(item)
        by_source[item[2]["source"]].append(item)

    selected = []
    selected_ids = set()
    score_by_id = {ch["id"]: (score, latency) for score, latency, ch in ranked}

    # 0. Garantizar los 12 canales oficiales de YouTube Live en español
    for _, _, ch in ranked:
        if ch.get("stream_type") == "youtube_live" and ch["id"] not in selected_ids:
            selected.append(ch)
            selected_ids.add(ch["id"])

    # 1. Prioridad protegida para canales rescatados de v1.0 (especialmente Cine / Series / Noticias)
    protected_v1_items = [item for item in ranked if item[2].get("protected_v1")]
    for _, _, ch in protected_v1_items[:260]:
        if len(selected) >= max_channels:
            break
        if ch["id"] not in selected_ids:
            selected.append(ch)
            selected_ids.add(ch["id"])

    # 2. Garantizar todas las plataformas FAST activas
    source_floors = {
        "Pluto": 260,
        "Samsung": 120,
        "Plex": 55,
        "DistroTV": 20,
        "Roku": 25,
        "Xumo": 20,
        "Runtime": 20,
        "Canela": 20,
        "Rakuten": 15,
        "TDT": 80,
    }
    for src_name, floor in source_floors.items():
        cnt = sum(1 for c in selected if c["source"] == src_name)
        for _, _, ch in by_source.get(src_name, []):
            if len(selected) >= max_channels or cnt >= floor:
                break
            if ch["id"] not in selected_ids:
                selected.append(ch)
                selected_ids.add(ch["id"])
                cnt += 1

    # 3. Balance regional para 1,500 canales
    country_floors = {
        "Venezuela": 90,
        "España": 340,
        "México": 240,
        "Argentina": 140,
        "Colombia": 100,
        "Chile": 100,
        "EE.UU. Latino": 150,
        "Otros": 300,
    }
    for country, floor in country_floors.items():
        cnt = sum(1 for c in selected if c["country"] == country)
        for _, _, ch in by_country.get(country, []):
            if len(selected) >= max_channels or cnt >= floor:
                break
            if ch["id"] not in selected_ids:
                selected.append(ch)
                selected_ids.add(ch["id"])
                cnt += 1

    for _, _, ch in ranked:
        if len(selected) >= max_channels:
            break
        if ch["id"] not in selected_ids:
            selected.append(ch)
            selected_ids.add(ch["id"])

    selected.sort(key=lambda ch: (-score_by_id[ch["id"]][0], score_by_id[ch["id"]][1], ch["name"].lower()))
    return selected


# ======================== MOTOR DE GUÍA EPG REAL (XMLTV + TDT JSON) ========================

def _parse_xmltv_ts(ts_str):
    if not ts_str:
        return 0
    s = ts_str.strip()
    try:
        if " " in s:
            dt = datetime.strptime(s, "%Y%m%d%H%M%S %z")
        elif len(s) >= 14:
            dt = datetime.strptime(s[:14], "%Y%m%d%H%M%S").replace(tzinfo=timezone.utc)
        else:
            return 0
        return int(dt.timestamp())
    except Exception:
        return 0


def _norm_epg_name(name):
    dec = unicodedata.normalize("NFD", name or "")
    ascii_s = "".join(ch for ch in dec if unicodedata.category(ch) != "Mn")
    return re.sub(r"[^a-z0-9]+", "", ascii_s.lower())


def build_epg_catalog(curated_channels):
    """Descarga guías XMLTV y TDT JSON (-2h a +24h), cruza solo canales curados y comprime < 2 MB."""
    now_sec = int(time.time())
    win_start = now_sec - 7200       # -2 horas
    win_end = now_sec + 86400        # +24 horas

    # Índices de cruce hacia channel_id curados
    by_tvg_id = defaultdict(list)
    by_norm_name = defaultdict(list)
    for ch in curated_channels:
        cid = ch["id"]
        by_norm_name[_norm_epg_name(ch["name"])].append(cid)
        if ch.get("tvg_id"):
            by_tvg_id[ch["tvg_id"].strip().lower()].append(cid)
        if ch.get("pluto_id"):
            by_tvg_id[ch["pluto_id"].strip().lower()].append(cid)
        m_stvp = re.search(r"stvp-([A-Za-z0-9_-]+)", ch.get("url", ""))
        if m_stvp:
            by_tvg_id[m_stvp.group(1).lower()].append(cid)

    epg_by_channel = defaultdict(list)

    def download_feed(item):
        label, url = item
        return label, fetch_url(url, timeout=14)

    with ThreadPoolExecutor(max_workers=8) as pool:
        xml_feeds = list(pool.map(download_feed, EPG_XMLTV_URLS))
    tdt_json_raw = fetch_url(TDT_EPG_JSON_URL, timeout=12)

    # 1. Procesar TDTChannels JSON oficial
    if tdt_json_raw:
        try:
            for item in json.loads(tdt_json_raw):
                tname = str(item.get("name", "")).strip()
                matched_cids = set(by_tvg_id.get(tname.lower(), []))
                if not matched_cids:
                    short = _norm_epg_name(tname.replace(".TV", ""))
                    matched_cids.update(by_norm_name.get(short, []))
                if not matched_cids:
                    continue
                for ev in item.get("events", []):
                    st = int(ev.get("hi") or 0)
                    en = int(ev.get("hf") or 0)
                    if en <= win_start or st >= win_end or st <= 0 or en <= st:
                        continue
                    title = clean_html_text(ev.get("t", ""), 90)
                    if not title:
                        continue
                    prog = {
                        "start": st,
                        "end": en,
                        "title": title,
                        "desc": clean_html_text(ev.get("d", ""), 220),
                        "cat": clean_html_text(ev.get("g", ""), 40),
                    }
                    for cid in matched_cids:
                        epg_by_channel[cid].append(prog)
        except Exception:
            pass

    # 2. Procesar XMLTV (Pluto, Samsung, Plex, TDT XML)
    for label, xml_text in xml_feeds:
        if not xml_text or "<tv" not in xml_text[:600]:
            continue
        try:
            root = ET.fromstring(xml_text)
        except Exception:
            continue

        xml_id_to_cids = defaultdict(set)
        for ch_el in root.findall("channel"):
            xid = (ch_el.get("id") or "").strip()
            if not xid:
                continue
            for cid in by_tvg_id.get(xid.lower(), []):
                xml_id_to_cids[xid].add(cid)
            for dn_el in ch_el.findall("display-name"):
                dn = _norm_epg_name(dn_el.text or "")
                for cid in by_norm_name.get(dn, []):
                    xml_id_to_cids[xid].add(cid)

        for prog_el in root.findall("programme"):
            xid = (prog_el.get("channel") or "").strip()
            matched_cids = xml_id_to_cids.get(xid)
            if not matched_cids:
                continue
            st = _parse_xmltv_ts(prog_el.get("start"))
            en = _parse_xmltv_ts(prog_el.get("stop"))
            if en <= win_start or st >= win_end or st <= 0 or en <= st:
                continue
            title_el = prog_el.find("title")
            title = clean_html_text(title_el.text if title_el is not None else "", 90)
            if not title:
                continue
            desc_el = prog_el.find("desc")
            cat_el = prog_el.find("category")
            prog = {
                "start": st,
                "end": en,
                "title": title,
                "desc": clean_html_text(desc_el.text if desc_el is not None else "", 220),
                "cat": clean_html_text(cat_el.text if cat_el is not None else "", 40),
            }
            for cid in matched_cids:
                epg_by_channel[cid].append(prog)

    # Ordenar, deduplicar y compactar < 2 MB
    final_epg = {}
    for cid, progs in epg_by_channel.items():
        progs.sort(key=lambda p: p["start"])
        deduped = []
        seen = set()
        for p in progs:
            k = (p["start"], p["title"])
            if k not in seen:
                seen.add(k)
                deduped.append(p)
            if len(deduped) >= 24:
                break
        if deduped:
            final_epg[cid] = deduped

    payload = {"updated": now_sec, "channels": final_epg}
    encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(encoded) > EPG_MAX_BYTES:
        for cid in final_epg:
            final_epg[cid] = [
                {**p, "desc": p["desc"][:110]} for p in final_epg[cid][:14]
            ]
        payload = {"updated": now_sec, "channels": final_epg}
        encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(encoded) > EPG_MAX_BYTES:
        for cid in final_epg:
            final_epg[cid] = [
                {**p, "desc": p["desc"][:60]} for p in final_epg[cid][:8]
            ]
        payload = {"updated": now_sec, "channels": final_epg}

    return payload


# ======================== VOD: ARCHIVE.ORG CLÁSICO Y RETRO ========================

ARCHIVE_QUERIES = [
    ("Cine Clásico", 'mediatype:movies AND (title:("Star Trek" OR "Viaje a las Estrellas") OR subject:("Star Trek" OR "Viaje a las Estrellas")) AND (language:(spa OR Spanish) OR title:(español OR espanol OR latino OR castellano OR VOScastellano))'),
    ("Series y Novelas", 'mediatype:movies AND language:(spa OR Spanish) AND (title:(Bonanza OR "El Fugitivo" OR "Los Invasores" OR "Dimensión Desconocida" OR "Perdidos en el espacio" OR "Hechizada" OR "El Zorro" OR "Cantinflas" OR "Tex Avery" OR "Pinky" OR "Pantera Rosa" OR "Mazinger" OR "El Chavo"))'),
    ("Cine Clásico", 'mediatype:movies AND language:(spa OR Spanish) AND year:[1920 TO 1995] AND (subject:(cinema OR movie OR movies OR pelicula OR peliculas OR film OR cine OR classic OR mexican OR spanish OR drama OR comedia OR western OR terror OR scifi) OR collection:(feature_films OR moviesandfilms))'),
    ("Cine Clásico", 'mediatype:movies AND language:(spa OR Spanish) AND (title:("cine mexicano" OR "cine de oro" OR "pelicula completa" OR "pelicula mexicana" OR "cantinflas" OR "pedro infante" OR "bunuel" OR "frankenstein" OR "chaplin" OR "western" OR "vaquero") OR subject:("cine mexicano" OR "cine clasico" OR "cine español" OR "cine de oro" OR "western"))'),
    ("Cine", 'mediatype:movies AND language:(spa OR Spanish) AND (subject:(pelicula OR peliculas OR cine OR cinema OR film OR "feature film" OR accion OR action OR scifi OR "sci-fi") OR title:(pelicula OR cine OR accion OR oeste))'),
    ("Series y Novelas", 'mediatype:movies AND language:(spa OR Spanish) AND (title:(episodio OR capitulo OR temporada OR serie) OR subject:(serie OR television OR anime OR novela OR animation))'),
]

EPISODE_NUM_RE = re.compile(r"(?:episodio|ep\.?|capitulo|cap\.?|tp\s*|e)\s*0*(\d{1,3})", re.IGNORECASE)
YEAR_RE = re.compile(r"\b(19[2-9]\d|20[0-2]\d)\b")


def _extract_year(raw_year, title):
    if raw_year is not None:
        m = YEAR_RE.search(str(raw_year))
        if m:
            return int(m.group(1))
    m = YEAR_RE.search(title or "")
    return int(m.group(1)) if m else 1975


def _infer_vod_country(text_blob):
    low = text_blob.lower()
    if any(k in low for k in ("mexic", "méxic", "cantinflas", "pedro infante", "tin tan", "televisa", "chavo")):
        return "México"
    if any(k in low for k in ("españ", "espan", "madrid", "barcelona", "rtve", "castellano")):
        return "España"
    if any(k in low for k in ("argentin", "buenos aires", "telefe", "patagonia")):
        return "Argentina"
    if any(k in low for k in ("colombi", "bogot", "medell")):
        return "Colombia"
    if any(k in low for k in ("venezuel", "caracas")):
        return "Venezuela"
    if any(k in low for k in ("chil", "santiago de chile", "valparaiso")):
        return "Chile"
    return "Otros"


def _res_from_height(height):
    try:
        h = int(float(height))
    except (TypeError, ValueError):
        return "Auto"
    if h >= 2160:
        return "2160p"
    if h >= 1080:
        return "1080p"
    if h >= 720:
        return "720p"
    if h >= 576:
        return "576p"
    if h >= 480:
        return "480p"
    if h > 0:
        return "360p"
    return "Auto"


async def _verify_vod_assets_async(candidates):
    sem = asyncio.Semaphore(30)
    timeout = aiohttp.ClientTimeout(total=6.0)
    connector = aiohttp.TCPConnector(limit=35)

    async def inspect_item(session, cand):
        ident = cand["identifier"]
        async with sem:
            try:
                async with session.get(f"https://archive.org/metadata/{ident}") as resp:
                    if resp.status != 200:
                        return None
                    meta = await resp.json(content_type=None)
            except Exception:
                return None

        md = meta.get("metadata", {})
        title = clean_html_text(md.get("title") or cand.get("title") or ident, 120)
        if (
            not title
            or CRYPTIC_CODE_TITLE_RE.match(title)
            or ADULT_OR_SPAM_RE.search(f"{title} {md.get('subject', '')} {ident}")
        ):
            return None

        files = meta.get("files", [])
        media_files = []
        for f in files:
            fname = f.get("name", "")
            low = fname.lower()
            if not low.endswith((".mp4", ".m3u8")):
                continue
            if low.endswith("_512kb.mp4"):
                continue
            size = 0
            try:
                size = int(f.get("size") or 0)
            except ValueError:
                pass
            if 0 < size < 3_000_000:
                continue
            length_sec = 0
            try:
                length_sec = int(float(f.get("length") or 0))
            except (TypeError, ValueError):
                pass
            height = f.get("height")
            media_files.append((fname, size, length_sec, height))

        if not media_files:
            return None

        poster_url = f"https://archive.org/services/img/{ident}"
        poster_ok = False
        async with sem:
            try:
                async with session.head(poster_url, allow_redirects=True) as pr:
                    ct = (pr.headers.get("Content-Type") or "").lower()
                    if pr.status == 200 and "image/" in ct:
                        poster_ok = True
            except Exception:
                pass
        if not poster_ok:
            return None

        ep_entries = []
        for fname, _, length_sec, height in sorted(media_files, key=lambda x: x[0].lower()):
            m_ep = EPISODE_NUM_RE.search(fname)
            if m_ep:
                ep_entries.append((int(m_ep.group(1)), fname, length_sec, height))

        year = _extract_year(md.get("year") or cand.get("year"), title)
        synopsis = clean_html_text(md.get("description") or cand.get("description") or f"{title} ({year}) en Archive.org.", 260)
        subject_str = clean_html_text(md.get("subject") or cand.get("subject") or "", 160)
        country = _infer_vod_country(f"{title} {subject_str} {synopsis}")

        if len(ep_entries) >= 2 or (len(media_files) >= 3 and cand["bucket"] == "Series y Novelas"):
            chosen_eps = ep_entries if len(ep_entries) >= 2 else [(i + 1, fn, lsec, h) for i, (fn, _, lsec, h) in enumerate(sorted(media_files)[:24])]
            chosen_eps = chosen_eps[:24]
            first_url = f"https://archive.org/download/{ident}/{urllib.parse.quote(chosen_eps[0][1])}"
            async with sem:
                try:
                    async with session.head(first_url, allow_redirects=True) as vr:
                        if vr.status >= 400:
                            return None
                except Exception:
                    return None

            episodes = []
            seen_ep_num = set()
            best_res = "Auto"
            total_dur_min = 0
            for ep_num, fname, lsec, height in sorted(chosen_eps):
                if ep_num in seen_ep_num:
                    continue
                seen_ep_num.add(ep_num)
                if best_res == "Auto":
                    best_res = _res_from_height(height)
                if lsec > 0 and total_dur_min == 0:
                    total_dur_min = max(1, lsec // 60)
                ep_title = re.sub(r"\.(?:mp4|m3u8)$", "", os.path.basename(fname), flags=re.IGNORECASE)
                ep_url = f"https://archive.org/download/{ident}/{urllib.parse.quote(fname)}"
                episodes.append({
                    "id": f"arch-{ident}-e{ep_num}",
                    "num": ep_num,
                    "title": clean_html_text(ep_title, 70),
                    "url": ep_url,
                    "stream_url": ep_url,
                })
            if len(episodes) < 2:
                return None

            series_id = f"arch-ser-{slugify(ident)[:32]}"
            genre = "Infantil" if any(k in f"{title} {subject_str}".lower() for k in ("infantil", "cartoon", "pinky", "pantera rosa", "tex avery", "chavo")) else "Series y Novelas"
            return ("series", {
                "id": series_id,
                "title": title,
                "year": year,
                "duration": total_dur_min,
                "genre": genre,
                "cat": genre,
                "country": country,
                "origin": country,
                "poster": poster_url,
                "synopsis": synopsis,
                "source": "Archive.org",
                "res": best_res,
                "detail_url": f"{CATALOG_BASE_URL}/series/{series_id}.json",
                "episodes": episodes,
                "seasons": [{"season": 1, "episodes": episodes}],
            })

        media_files.sort(key=lambda x: (0 if x[0].lower().endswith(".m3u8") else 1, abs(x[1] - 450_000_000)))
        best_file, _, best_len_sec, best_height = media_files[0]
        stream_url = f"https://archive.org/download/{ident}/{urllib.parse.quote(best_file)}"

        async with sem:
            try:
                async with session.head(stream_url, allow_redirects=True) as vr:
                    if vr.status >= 400:
                        return None
            except Exception:
                return None

        genre = "Cine Clásico" if (year <= 1995 or cand["bucket"] == "Cine Clásico") else normalize_category(subject_str, title, year)
        if genre == "Entretenimiento":
            genre = "Cine Clásico" if year <= 1995 else "Cine"

        duration_min = max(1, best_len_sec // 60) if best_len_sec > 0 else 0
        return ("movie", {
            "id": f"arch-mov-{slugify(ident)[:32]}",
            "title": title,
            "year": year,
            "duration": duration_min,
            "duration_min": duration_min,
            "genre": genre,
            "cat": genre,
            "country": country,
            "origin": country,
            "poster": poster_url,
            "synopsis": synopsis,
            "source": "Archive.org",
            "res": _res_from_height(best_height),
            "stream_url": stream_url,
            "url": stream_url,
        })

    async with aiohttp.ClientSession(timeout=timeout, connector=connector, headers=DEFAULT_HEADERS) as session:
        return await asyncio.gather(*(inspect_item(session, c) for c in candidates))


def extract_archive_vod():
    candidates = []
    seen_idents = set()

    for bucket, query in ARCHIVE_QUERIES:
        enc_q = urllib.parse.quote(query)
        rows = 40 if "Star Trek" in query or "Bonanza" in query else 85
        search_url = (
            f"https://archive.org/advancedsearch.php?q={enc_q}"
            f"&fl[]=identifier&fl[]=title&fl[]=year&fl[]=description&fl[]=subject"
            f"&sort[]=downloads+desc&rows={rows}&page=1&output=json"
        )
        raw = fetch_url(search_url, timeout=14)
        if not raw:
            continue
        try:
            docs = json.loads(raw).get("response", {}).get("docs", [])
            for doc in docs:
                ident = doc.get("identifier")
                if not ident or ident in seen_idents:
                    continue
                blob = f"{ident} {doc.get('title', '')} {doc.get('subject', '')}"
                if ADULT_OR_SPAM_RE.search(blob):
                    continue
                seen_idents.add(ident)
                doc["bucket"] = bucket
                candidates.append(doc)
        except Exception:
            continue

    print(f"  -> Archive.org: verificando {len(candidates)} candidatos VOD retro/clásicos (MP4/HLS + póster)...")
    if aiohttp is not None and candidates:
        results = asyncio.run(_verify_vod_assets_async(candidates))
    else:
        results = []

    movies, series = [], []
    for item in results:
        if not item:
            continue
        kind, payload = item
        if kind == "movie":
            movies.append(payload)
        else:
            series.append(payload)

    return movies, series


def save(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    raw = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    with open(path, "wb") as f:
        f.write(raw)
    with gzip.open(f"{path}.gz", "wb") as gz:
        gz.write(raw)


def main():
    t_start = time.perf_counter()

    print("[1/6] Extrayendo fuentes FAST dinámicas (Pluto TV + Samsung TV Plus)...")
    p_live = extract_pluto_live()
    s_live = extract_samsung_tv_plus()

    print("[2/6] Extrayendo listas FAST y abiertas (Plex, DistroTV, Roku, Xumo, Runtime, Free-TV, TDT, iptv-org)...")
    m_live = parse_m3u_sources()

    all_live = p_live + s_live + m_live
    print(f"[3/6] Validando {len(all_live)} canales nuevos (8 KB audio ES + resolución + ABR, timeout {VALIDATION_TIMEOUT_SEC}s)...")
    clean_live, _, stream_meta, valid_logos, stats = validate_and_clean_channels(all_live, VALIDATION_TIMEOUT_SEC)

    print("[4/6] Auditando y rescatando canales faltantes de v1.0 (timeout 4.5s + 2 reintentos)...")
    v1_raw = load_v1_baseline_channels()
    v1_missing = prepare_v1_missing_candidates(v1_raw, clean_live)
    v1_rescued, v1_dead, v1_meta, v1_logos, v1_stats = validate_and_clean_channels(
        v1_missing,
        timeout_sec=RESCUE_TIMEOUT_SEC,
        retries=RESCUE_RETRIES,
        allow_multi_audio=True,
    )
    print(
        f"  -> Auditoría v1.0: total_v1={len(v1_raw)}, faltantes_probados={len(v1_missing)}, "
        f"rescatados={len(v1_rescued)}, muertos={len(v1_dead)}"
    )

    combined_clean = clean_live + v1_rescued
    stream_meta.update(v1_meta)
    valid_logos.update(v1_logos)
    deduped_live = deduplicate_channels_with_backups(combined_clean, stream_meta, valid_logos)
    curated_live = build_curated_channels(deduped_live, stream_meta, valid_logos, CURATED_MAX_CHANNELS)

    v1_in_curated = [c for c in curated_live if c.get("protected_v1")]
    v1_cinema_rescued = [c["name"] for c in v1_in_curated if c["cat"] in ("Cine", "Cine Clásico", "Series y Novelas")]

    print("[5/6] Construyendo guía EPG XMLTV + TDTChannels (-2h a +24h)...")
    epg_payload = build_epg_catalog(curated_live)
    epg_covered = len(epg_payload["channels"])
    epg_coverage_pct = round((epg_covered / max(1, len(curated_live))) * 100.0, 1)
    print(f"  -> EPG generada para {epg_covered}/{len(curated_live)} canales ({epg_coverage_pct}%)")

    print("[6/6] Extrayendo VOD Clásico & Retro (Star Trek, Bonanza, El Fugitivo, Westerns, Cine de Oro)...")
    movies, series = extract_archive_vod()

    country_counts = defaultdict(int)
    category_counts = defaultdict(int)
    source_counts = defaultdict(int)
    res_counts = defaultdict(int)
    belt_counts = defaultdict(int)
    with_backups_count = 0
    yt_live_count = 0
    for ch in curated_live:
        country_counts[ch["country"]] += 1
        category_counts[ch["cat"]] += 1
        source_counts[ch["source"]] += 1
        res_counts[ch["res"]] += 1
        belt_counts[ch.get("belt", ch["source"])] += 1
        if ch.get("backup_urls"):
            with_backups_count += 1
        if ch.get("stream_type") == "youtube_live":
            yt_live_count += 1

    rescue_report = {
        "v1_total_raw": len(v1_raw),
        "v1_missing_tested": len(v1_missing),
        "v1_rescued_alive": len(v1_rescued),
        "v1_dead": len(v1_dead),
        "v1_protected_in_curated": len(v1_in_curated),
        "v1_rescued_cinema_sample": v1_cinema_rescued[:30],
        "v1_dead_sample": v1_dead[:25],
    }

    save(os.path.join(OUTPUT_DIR, "live_es.json"), {"channels": deduped_live})
    save(os.path.join(OUTPUT_DIR, "live_es_curated.json"), {"channels": curated_live})
    save(os.path.join(OUTPUT_DIR, "epg_es.json"), epg_payload)
    save(os.path.join(OUTPUT_DIR, "vod_movies_es.json"), {"movies": movies})
    save(os.path.join(OUTPUT_DIR, "vod_series_es.json"), {"series": series})
    save(os.path.join(OUTPUT_DIR, "v1_rescue_report.json"), rescue_report)

    for ser in series:
        save(
            os.path.join(SERIES_DETAIL_DIR, f"{ser['id']}.json"),
            {
                "id": ser["id"],
                "title": ser["title"],
                "origin": ser["origin"],
                "synopsis": ser.get("synopsis", ""),
                "poster": ser.get("poster", ""),
                "seasons": ser.get("seasons", []),
            },
        )

    save(
        os.path.join(OUTPUT_DIR, "manifest.json"),
        {
            "updated": int(time.time()),
            "version": "2.2.0",
            "channels_count": len(deduped_live),
            "curated_count": len(curated_live),
            "channels_with_backups_count": with_backups_count,
            "youtube_live_count": yt_live_count,
            "curated_file": "live_es_curated.json",
            "epg_file": "epg_es.json",
            "epg_channels_count": epg_covered,
            "epg_coverage_pct": epg_coverage_pct,
            "channels_raw_count": len(all_live) + len(v1_missing),
            "channels_filtered_count": (len(all_live) + len(v1_missing)) - len(combined_clean),
            "v1_rescued_count": len(v1_rescued),
            "v1_protected_in_curated": len(v1_in_curated),
            "movies_count": len(movies),
            "series_count": len(series),
            "country_counts": dict(country_counts),
            "category_counts": dict(category_counts),
            "source_counts": dict(source_counts),
            "belt_counts": dict(belt_counts),
            "res_counts": dict(res_counts),
        },
    )

    elapsed = time.perf_counter() - t_start
    print(f"Resumen validación nueva: {stats}")
    print(f"Resumen rescate v1.0: {v1_stats}")
    print(f"Deduplicados globales: {len(deduped_live)} | Curados: {len(curated_live)} | Con backup_urls: {with_backups_count} | YouTube Live: {yt_live_count}")
    print(f"Por plataforma FAST (curados): {dict(source_counts)}")
    print(f"Por cinturón satelital / FAST (curados): {dict(belt_counts)}")
    print(f"Por país (curados): {dict(country_counts)}")
    print(f"Por categoría (curados): {dict(category_counts)}")
    print(f"Por resolución nativa (curados): {dict(res_counts)}")
    print(f"VOD: {len(movies)} películas, {len(series)} series | EPG: {epg_covered} ({epg_coverage_pct}%)")
    print(f"¡Listo en {elapsed:.2f}s! Catálogo v2.2 oficial generado en dist/")


if __name__ == "__main__":
    main()
