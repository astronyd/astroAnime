import { useEffect, useState } from "react";
import { ExternalLink, ShieldCheck } from "lucide-react";
import { api } from "../api";
import { t } from "../i18n";
import { CreatorSignature } from "../components/CreatorSignature";
import type { AppInfo, AppSettings } from "../types";

export function AboutPage({ settings }: { settings: AppSettings }) {
  const lang = settings.languages.ui_language;
  const [info, setInfo] = useState<AppInfo | null>(null);

  useEffect(() => {
    void api.getAppInfo().then(setInfo).catch(() => null);
  }, []);

  return (
    <div className="mx-auto max-w-3xl space-y-6 pb-16">
      <div className="glass-panel flex flex-col items-center gap-4 rounded-3xl p-8 text-center">
        <img src="/astroanime-logo.svg" alt="astroAnime logo" className="h-24 w-24 rounded-2xl shadow-lg shadow-violet-600/25" />
        <div>
          <h1 className="text-3xl font-bold tracking-tight text-white">astroAnime</h1>
          <p className="mt-1 text-xs font-mono text-sky-300">
            v{info?.version ?? "0.1.4"} · {info?.platform ?? "linux-x86_64"} · Fedora Desktop Edition
          </p>
        </div>

        <CreatorSignature />

        <button
          type="button"
          onClick={() => void api.openExternalUrl("https://github.com/astronyd")}
          className="inline-flex items-center gap-2 rounded-xl border border-violet-400/35 bg-violet-500/15 px-4 py-2 text-xs font-medium text-violet-200 hover:bg-violet-500/25"
        >
          <ExternalLink className="h-3.5 w-3.5" />
          github.com/astronyd
        </button>
      </div>

      <section className="glass-panel rounded-2xl p-6 space-y-2">
        <div className="flex items-center gap-2 text-sky-300">
          <ShieldCheck className="h-5 w-5" />
          <h2 className="text-base font-semibold text-white">{t(lang, "about.privacyTitle")}</h2>
        </div>
        <p className="text-sm leading-relaxed text-slate-300">{t(lang, "about.privacyBody")}</p>
      </section>

      <section className="glass-panel rounded-2xl p-6 space-y-3 text-sm text-slate-300">
        <h2 className="text-base font-semibold text-white">{t(lang, "about.licensesTitle")}</h2>
        <ul className="list-disc space-y-1.5 pl-5 text-xs text-slate-400">
          <li>astroAnime — MIT License, Copyright © 2026 Justin (https://github.com/astronyd)</li>
          <li>Tauri 2, React, Vite, Tailwind CSS, Lucide Icons, Tokio, Serde, Rusqlite (MIT / Apache-2.0 / ISC)</li>
          <li>libmpv — Dynamically linked system media engine (LGPL-2.1+ / GPL-2.0+)</li>
          <li>Architectural Linux libmpv reference: Anilili Desktop (MIT No Attribution, Copyright 2026 sanilili)</li>
          <li>Optional public APIs: AniList GraphQL, AniSkip v2, AniLiberty API v1, AnimeVost API v1, Self-hosted Jellyfin</li>
        </ul>
      </section>
    </div>
  );
}
