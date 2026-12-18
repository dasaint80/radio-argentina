"use strict";

// Radio Argentina for the browser / Windows (installable web app).
// Stations come from the app's own list, stations.json, next to this file.

const STATIONS_URL = "stations.json";
const CACHE_KEY = "ra.stations.v2";
const POPULAR_MAX = 100;
const RECENT_MAX = 15;
const OTHER = "Other / unknown";
const TABS = [
  ["fav", "Favorites"],
  ["popular", "Popular"],
  ["prov", "Provinces"],
  ["recent", "Recent"],
  ["all", "All A–Z"],
];

const $ = (id) => document.getElementById(id);
const audio = $("audio");

const state = {
  stations: [],
  favorites: readJson("ra.favorites", []),
  recent: readJson("ra.recent", []),
  tab: null,
  province: null,
  query: "",
  loading: false,
  error: null,
  hiddenHttp: 0,
  // playback
  queue: [],
  index: -1,
  wantPlaying: false,
  status: "idle", // idle | connecting | playing | paused | error
  message: "",
};
state.tab = state.favorites.length ? "fav" : "popular";

// ---- storage -------------------------------------------------------------------------------

function readJson(key, fallback) {
  try {
    const v = JSON.parse(localStorage.getItem(key));
    return v ?? fallback;
  } catch {
    return fallback;
  }
}

function writeJson(key, value) {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch (e) {
    console.warn("storage full?", e);
  }
}

// ---- station directory ---------------------------------------------------------------------

function fold(s) {
  return s.normalize("NFD").replace(/\p{M}+/gu, "").toLowerCase();
}

/**
 * Reads stations.json ({ stations: [{ id, name, url, logo, province, band, hls, rank }] }).
 * Drops http-only streams, which browsers block on https pages (the Android app plays them).
 */
function parse(raw) {
  const list = Array.isArray(raw) ? raw : raw.stations || [];
  const out = [];
  let http = 0;
  for (const o of list) {
    const url = (o.url || "").trim();
    const name = (o.name || "").trim();
    if (!o.id || !name || !url) continue;
    if (url.startsWith("http:")) { http++; continue; }
    if (!url.startsWith("https:")) continue;
    out.push({
      id: o.id,
      name,
      url,
      favicon: (o.logo || "").startsWith("https:") ? o.logo : "",
      province: (o.province || "").trim(),
      codec: (o.band || "").trim(),
      bitrate: 0,
      hls: !!o.hls || /\.m3u8(\?|$)/i.test(url),
      clicks: o.rank | 0,
      tags: "",
    });
  }
  out.sort((a, b) => a.name.localeCompare(b.name, "es", { sensitivity: "base" }));
  return { stations: out, http };
}

async function refreshStations() {
  if (state.loading) return;
  state.loading = true;
  renderTop();
  try {
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), 20000);
    const res = await fetch(STATIONS_URL, { cache: "no-cache", signal: ctl.signal });
    clearTimeout(timer);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const { stations, http } = parse(await res.json());
    if (stations.length) {
      state.stations = stations;
      state.hiddenHttp = http;
      state.error = null;
      writeJson(CACHE_KEY, { at: Date.now(), http, stations });
      refreshSaved();
    }
  } catch (e) {
    console.warn("station refresh failed", e);
    if (!state.stations.length) state.error = "Couldn't load stations. Check your connection, then press ⟳.";
  } finally {
    state.loading = false;
    renderAll();
  }
}

/** Shows the saved list at once, then fetches the current one (it's small). */
function loadStations() {
  const cached = readJson(CACHE_KEY, null);
  if (cached?.stations?.length) {
    state.stations = cached.stations;
    state.hiddenHttp = cached.http | 0;
    refreshSaved();
    renderAll();
  }
  refreshStations();
}

/**
 * Points saved stations at the current list: same id, else same stream, else same name.
 * Saved stations that are no longer listed are dropped.
 */
function refreshSaved() {
  const norm = (u) => u.replace(/\/+$/, "").toLowerCase();
  const byId = new Map(state.stations.map((s) => [s.id, s]));
  const byUrl = new Map(state.stations.map((s) => [norm(s.url), s]));
  const byName = new Map(state.stations.map((s) => [fold(s.name), s]));
  const match = (s) => byId.get(s.id) || byUrl.get(norm(s.url || "")) || byName.get(fold(s.name || ""));
  const dedupe = (list) => list.filter((s, i) => list.findIndex((t) => t.id === s.id) === i);
  state.favorites = dedupe(state.favorites.map(match).filter(Boolean));
  state.recent = dedupe(state.recent.map(match).filter(Boolean));
  writeJson("ra.favorites", state.favorites);
  writeJson("ra.recent", state.recent);
}

// ---- lists ---------------------------------------------------------------------------------

const provinceOf = (s) => s.province || OTHER;

function provinces() {
  const counts = new Map();
  for (const s of state.stations) counts.set(provinceOf(s), (counts.get(provinceOf(s)) || 0) + 1);
  return [...counts].sort((a, b) => (a[0] === OTHER) - (b[0] === OTHER) || b[1] - a[1]);
}

function search(query) {
  const q = fold(query).trim();
  if (!q) return [];
  const words = q.split(/\s+/);
  const hits = [];
  for (const s of state.stations) {
    const name = fold(s.name);
    const rest = fold(`${s.tags} ${s.province}`);
    let score;
    if (name.startsWith(q)) score = 0;
    else if (name.includes(q)) score = 1;
    else if (words.every((w) => name.includes(w))) score = 2;
    else if (words.every((w) => name.includes(w) || rest.includes(w))) score = 3;
    else continue;
    hits.push([s, score]);
  }
  return hits.sort((a, b) => a[1] - b[1] || b[0].clicks - a[0].clicks).map((h) => h[0]);
}

function currentList() {
  if (state.query.trim()) return search(state.query);
  switch (state.tab) {
    case "fav": return state.favorites;
    case "recent": return state.recent;
    case "popular": return [...state.stations].sort((a, b) => b.clicks - a.clicks).slice(0, POPULAR_MAX);
    case "all": return state.stations;
    case "prov": {
      const p = state.province ?? provinces()[0]?.[0];
      return state.stations.filter((s) => provinceOf(s) === p).sort((a, b) => b.clicks - a.clicks);
    }
  }
  return [];
}

const isFavorite = (id) => state.favorites.some((s) => s.id === id);

function toggleFavorite(s) {
  state.favorites = isFavorite(s.id) ? state.favorites.filter((f) => f.id !== s.id) : [...state.favorites, s];
  writeJson("ra.favorites", state.favorites);
}

function markPlayed(s) {
  state.recent = [s, ...state.recent.filter((r) => r.id !== s.id)].slice(0, RECENT_MAX);
  writeJson("ra.recent", state.recent);
}

function subtitle(s) {
  const fmt = s.codec ? (s.bitrate > 0 ? `${s.codec} ${s.bitrate} kbps` : s.codec) : "";
  return [s.province, fmt].filter(Boolean).join(" · ");
}

// ---- playback ------------------------------------------------------------------------------

let hls = null;
let attachId = 0; // ignores events from a stream that was already replaced
let retries = 0;
let everPlayed = false;
let retryTimer = 0;
let watchdog = 0;

const current = () => state.queue[state.index] || null;

function setStatus(status, message = "") {
  state.status = status;
  state.message = message;
  renderPlayer();
}

function detach() {
  clearTimeout(retryTimer);
  clearTimeout(watchdog);
  attachId++;
  if (hls) { hls.destroy(); hls = null; }
  audio.pause();
  audio.removeAttribute("src");
  audio.load();
}

function attach() {
  const s = current();
  if (!s) return;
  detach();
  const id = attachId;
  setStatus("connecting", retries ? "No connection — retrying…" : "Connecting…");
  // A stream that never starts counts as a failure, so the retry logic takes over.
  watchdog = setTimeout(() => id === attachId && state.status === "connecting" && failed(), 20000);

  const nativeHls = audio.canPlayType("application/vnd.apple.mpegurl");
  if (s.hls && !nativeHls && window.Hls?.isSupported()) {
    hls = new Hls({ enableWorker: true });
    hls.on(Hls.Events.ERROR, (_e, data) => { if (data.fatal && id === attachId) failed(); });
    hls.loadSource(s.url);
    hls.attachMedia(audio);
  } else {
    audio.src = s.url;
  }
  audio.play().catch((err) => {
    if (id !== attachId) return;
    if (err.name === "NotAllowedError") {
      // Browser autoplay rule: needs a click first.
      state.wantPlaying = false;
      detach();
      setStatus("paused", "Press play to start");
    } else if (err.name !== "AbortError") {
      failed();
    }
  });
}

/** Keeps retrying through dead connections; gives up quickly on a station that never played. */
function failed() {
  if (!state.wantPlaying) return;
  clearTimeout(watchdog);
  retries++;
  const limit = everPlayed || !navigator.onLine ? 60 : 3;
  if (retries > limit) {
    detach();
    state.wantPlaying = false;
    setStatus("error", "This station isn't working right now. Try another one.");
    return;
  }
  setStatus("connecting", navigator.onLine ? "Connection lost — retrying…" : "Offline — waiting for a connection…");
  clearTimeout(retryTimer);
  retryTimer = setTimeout(() => state.wantPlaying && attach(), Math.min(2000 * retries, 10000));
}

audio.addEventListener("playing", () => {
  clearTimeout(watchdog);
  retries = 0;
  everPlayed = true;
  setStatus("playing", "Live");
});
audio.addEventListener("waiting", () => { if (state.wantPlaying) setStatus("connecting", "Buffering…"); });
audio.addEventListener("error", () => { if (audio.getAttribute("src") || hls) failed(); });
// The server closed the stream: rejoin the same station.
audio.addEventListener("ended", () => { if (state.wantPlaying) failed(); });
window.addEventListener("online", () => { if (state.wantPlaying && state.status !== "playing") { retries = 0; attach(); } });

function playFrom(list, index) {
  if (!list.length) return;
  state.queue = [...list];
  state.index = index;
  startCurrent();
}

function startCurrent() {
  const s = current();
  if (!s) return;
  state.wantPlaying = true;
  retries = 0;
  everPlayed = false;
  attach();
  markPlayed(s);
  updateMediaSession();
  renderPlayer();
  highlightRows();
  if (state.tab === "recent" && !state.query) renderList();
}

function togglePlay() {
  if (!current()) {
    if (state.recent.length) playFrom(state.recent, 0);
    return;
  }
  if (state.wantPlaying) {
    state.wantPlaying = false;
    detach(); // live radio: stop downloading, rejoin "now" on play
    setStatus("paused", "Paused");
  } else {
    state.wantPlaying = true;
    retries = 0;
    attach();
  }
}

function step(delta) {
  if (state.queue.length < 1) return;
  state.index = (state.index + delta + state.queue.length) % state.queue.length;
  startCurrent();
}

function updateMediaSession() {
  if (!("mediaSession" in navigator)) return;
  const s = current();
  if (!s) return;
  navigator.mediaSession.metadata = new MediaMetadata({
    title: s.name,
    artist: subtitle(s) || "Radio Argentina",
    album: "Radio Argentina",
    artwork: s.favicon ? [{ src: s.favicon }] : [{ src: "icons/icon-512.png", sizes: "512x512", type: "image/png" }],
  });
}

if ("mediaSession" in navigator) {
  const ms = navigator.mediaSession;
  ms.setActionHandler("play", () => { if (!state.wantPlaying) togglePlay(); });
  ms.setActionHandler("pause", () => { if (state.wantPlaying) togglePlay(); });
  ms.setActionHandler("stop", () => { if (state.wantPlaying) togglePlay(); });
  ms.setActionHandler("nexttrack", () => step(1));
  ms.setActionHandler("previoustrack", () => step(-1));
}

// ---- rendering -----------------------------------------------------------------------------

function el(tag, props = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (k === "class") e.className = v;
    else if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (k in e) e[k] = v;
    else e.setAttribute(k, v);
  }
  e.append(...children);
  return e;
}

function renderTop() {
  $("refresh").classList.toggle("spin", state.loading);
  $("refresh").disabled = state.loading;
  $("query").placeholder = state.stations.length ? `Search ${state.stations.length} stations` : "Search stations";
}

function renderTabs() {
  const searching = !!state.query.trim();
  const tabs = $("tabs");
  tabs.hidden = searching;
  tabs.replaceChildren(...TABS.map(([id, label]) => el("button", {
    "aria-pressed": String(state.tab === id),
    onclick: () => { state.tab = id; renderAll(); $("list").scrollTop = 0; },
  }, id === "fav" ? `${label} (${state.favorites.length})` : label)));

  const provs = $("provinces");
  provs.hidden = searching || state.tab !== "prov";
  if (!provs.hidden) {
    const list = provinces();
    const selected = state.province ?? list[0]?.[0];
    provs.replaceChildren(...list.map(([name, n]) => el("button", {
      "aria-pressed": String(name === selected),
      onclick: () => { state.province = name; renderAll(); $("list").scrollTop = 0; },
    }, `${name} (${n})`)));
  }
}

function emptyMessage() {
  if (state.error && !state.stations.length) return state.error;
  if (!state.stations.length) return "Loading stations…";
  if (state.query.trim()) return `No station matches “${state.query.trim()}”.`;
  if (state.tab === "fav") return "No favorites yet.\nClick ☆ next to a station to keep it here.";
  if (state.tab === "recent") return "Stations you play will show up here.";
  return "Nothing here.";
}

function renderList() {
  const list = currentList();
  const main = $("list");
  if (!list.length) {
    main.replaceChildren(el("div", { class: "empty" }, emptyMessage()));
    return;
  }
  const playingId = current()?.id;
  const rows = list.map((s, i) => {
    const fav = isFavorite(s.id);
    return el("div", { class: "row" + (s.id === playingId ? " playing" : ""), "data-id": s.id },
      el("button", { class: "pick", title: `Play ${s.name}`, onclick: () => playFrom(list, i) },
        el("div", { class: "name" }, s.name),
        el("div", { class: "sub" }, subtitle(s))),
      el("button", {
        class: "star",
        "aria-pressed": String(fav),
        "aria-label": fav ? `Remove ${s.name} from favorites` : `Add ${s.name} to favorites`,
        title: fav ? "Remove from favorites" : "Add to favorites",
        onclick: () => {
          toggleFavorite(s);
          if (state.tab === "fav" && !state.query.trim()) renderAll();
          else { renderTabs(); renderList(); }
        },
      }, fav ? "★" : "☆"));
  });
  if (state.tab === "all" && !state.query.trim() && state.hiddenHttp) {
    rows.push(el("div", { class: "empty" },
      `${state.hiddenHttp} more stations only offer insecure (http) streams, which browsers block. They're in the Android app.`));
  }
  main.replaceChildren(...rows);
}

function highlightRows() {
  const id = current()?.id;
  for (const row of $("list").querySelectorAll(".row")) row.classList.toggle("playing", row.dataset.id === id);
}

function renderPlayer() {
  const s = current();
  $("np-station").textContent = s ? s.name : (state.recent.length ? `Last: ${state.recent[0].name}` : "Pick a station");
  const line = $("np-line");
  line.textContent = s ? state.message : "";
  line.classList.toggle("error", state.status === "error");
  const art = $("art");
  if (s?.favicon) {
    if (art.getAttribute("src") !== s.favicon) {
      art.hidden = false;
      art.onerror = () => { art.hidden = true; };
      art.src = s.favicon;
    }
  } else {
    art.hidden = true;
    art.removeAttribute("src");
  }
  const toggle = $("toggle");
  toggle.textContent = state.wantPlaying ? "⏸" : "▶";
  toggle.setAttribute("aria-label", state.wantPlaying ? "Pause" : "Play");
  toggle.classList.toggle("busy", state.status === "connecting");
  toggle.disabled = !s && !state.recent.length;
  $("prev").disabled = $("next").disabled = state.queue.length < 2;
  document.title = s && state.wantPlaying ? `${s.name} · Radio Argentina` : "Radio Argentina";
  if ("mediaSession" in navigator) navigator.mediaSession.playbackState = state.wantPlaying ? "playing" : (s ? "paused" : "none");
}

function renderAll() {
  renderTop();
  renderTabs();
  renderList();
  renderPlayer();
}

// ---- wiring --------------------------------------------------------------------------------

let searchTimer = 0;
$("query").addEventListener("input", (e) => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => { state.query = e.target.value; renderTabs(); renderList(); $("list").scrollTop = 0; }, 150);
});
$("refresh").addEventListener("click", refreshStations);
$("toggle").addEventListener("click", togglePlay);
$("next").addEventListener("click", () => step(1));
$("prev").addEventListener("click", () => step(-1));

const volume = $("volume");
volume.value = audio.volume = Number(localStorage.getItem("ra.volume") ?? 1);
volume.addEventListener("input", () => {
  audio.volume = Number(volume.value);
  localStorage.setItem("ra.volume", volume.value);
});

document.addEventListener("keydown", (e) => {
  const typing = e.target instanceof HTMLInputElement && e.target.type !== "range";
  if (e.key === "/" && !typing) { e.preventDefault(); $("query").focus(); return; }
  if (e.key === "Escape" && typing) { e.target.value = ""; state.query = ""; e.target.blur(); renderAll(); return; }
  if (typing || e.ctrlKey || e.altKey || e.metaKey) return;
  if (e.key === " " && !(e.target instanceof HTMLButtonElement)) { e.preventDefault(); togglePlay(); }
  else if (e.key === "n" || e.key === "N") step(1);
  else if (e.key === "p" || e.key === "P") step(-1);
});

// "Install app" button where the browser supports it (Edge, Chrome).
let installPrompt = null;
window.addEventListener("beforeinstallprompt", (e) => {
  e.preventDefault();
  installPrompt = e;
  $("install").hidden = false;
});
$("install").addEventListener("click", async () => {
  if (!installPrompt) return;
  installPrompt.prompt();
  await installPrompt.userChoice;
  installPrompt = null;
  $("install").hidden = true;
});
window.addEventListener("appinstalled", () => { $("install").hidden = true; });

if ("serviceWorker" in navigator && (location.protocol === "https:" || location.hostname === "localhost" || location.hostname === "127.0.0.1")) {
  navigator.serviceWorker.register("sw.js").catch((e) => console.warn("service worker", e));
}

renderAll();
loadStations();
