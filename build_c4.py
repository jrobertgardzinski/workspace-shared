#!/usr/bin/env python3
"""Generate C4-style architecture diagrams (Mermaid) for the workspace.

Hand-drawn architecture diagrams drift the moment the system changes, so this script derives
them from the two machine-readable sources of truth the workspace already maintains:

- the compose files of the three workspaces (shared, ../portal, ../formula) — the runtime topology: which containers exist, who calls whom over HTTP
  (service-to-service env URLs), who owns which datastore, who is attached to Kafka;
- the committed Pact files of the same three (<consumer>/pacts*/​*.json) — the contract-pinned interactions, which
  carry what compose cannot: the DIRECTION and semantics of the asynchronous flows (who produces
  which event, who consumes it) plus the verified HTTP contracts.

Output: docs/c4-architecture.md (Mermaid renders natively on GitHub).

Curated knowledge (kept small, marked in the output): browser-facing entry points, human labels
for env keys, the topic behind each pact message, and known events not yet pinned by a pact.

Usage: python3 build_c4.py
"""

import json
import re
from glob import glob
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "docs" / "c4-architecture.md"
WORKSPACES = [ROOT, ROOT.parent / "portal", ROOT.parent / "formula"]
COMPOSE_FILES = [
    ROOT / "docker-compose.identity.yml",
    ROOT / "docker-compose.observability.yml",
    ROOT.parent / "portal" / "docker-compose.yml",
    ROOT.parent / "formula" / "docker-compose.yml",
]

# ---------------------------------------------------------------- curated knowledge

FLAVOURS = {
    "security": "Micronaut",
    "email": "Quarkus",
    "memes": "Spring Boot",
    "comments": "Spring Boot",
    "paddock": "Javalin",
    "user-collections": "Helidon SE",
    "offboarding": "Helidon SE (process manager)",
    "formula": "JDK HttpServer",
    "portal-ui": "React + nginx (the gateway)",
    "idp": "Python (stub OIDC)",
    "image-encoder": "Python + Pillow",
    "sms": "Python (stub)",
    "push": "Python (stub)",
    "race-sim": "Python (stdlib)",
}

# Human intent behind a service-to-service env URL (fallback: the env key itself).
EDGE_LABELS = {
    "SECURITY_URL": "token check",
    "MEMES_URL": "meme lookup",
    "IMAGE_ENCODER_URL": "PNG→WebP",
    "RACE_SIM_URL": "run race (sealed)",
    "EMAIL_URL": "mail (best-effort)",
    "SMS_URL": "SMS (best-effort)",
    "PUSH_URL": "push (best-effort)",
    "SECURITY_SMS_URL": "MFA codes",
    "SECURITY_UPSTREAM": "/api: accounts",
    "MEMES_UPSTREAM": "/api: memes",
    "COMMENTS_UPSTREAM": "/api: comments",
    "COLLECTIONS_UPSTREAM": "/api: favourites",
    "QUARKUS_MAILER_HOST": "SMTP",
    "MEMES_S3_ENDPOINT": "image bytes (S3)",
}
OIDC_KEY = re.compile(r"OAUTH_PROVIDERS_.*_(TOKEN|USERINFO)_URL$")

# Browser-facing entry points (not derivable: UIs bake their API URLs at build time).
BROWSER_EDGES = [
    ("portal-ui", "the portal: page and /api"),
    ("paddock", "paddock PWA"),
    ("formula", "race viewer (SSE)"),
    ("security", "OAuth callback, the game's sign-in"),
    ("idp", "stub sign-in form"),
    ("mailpit", "dev inbox"),
]

# Topic behind each pact message description; message pacts state producer (=pact provider)
# and consumer, which compose alone cannot tell.
def topic_for(description: str, producer: str) -> str:
    if "mail request" in description:
        return "mail-requests"
    if "deletion requested fact" in description or description in ("an account gone answer", "an account stays answer"):
        return "security-events"
    if "portal content purged" in description or "portal purge failed" in description:
        return "offboarding-events"
    if "user content command" in description:
        return "content-commands"
    if "purged confirmation" in description:
        return {
            "microservice-memes": "memes-events",
            "microservice-comments": "comments-events",
            "microservice-user-collections": "usercollections-events",
        }[producer]
    if "meme deleted announcement" in description:
        return "memes-events"
    if "comments deleted announcement" in description:
        return "comments-events"
    raise ValueError(f"unknown message description: {description!r}")

# Async flows that exist in code but are not pinned by a pact (yet) — surfaced, not hidden.
EXTRA_ASYNC = []

# TWO PRODUCTS, not one (the owner's verdict, 2026-07-11, amended 2026-07-12: the paddock is the
# GAME's hub). They share only the kernel: identity and the notification channels, both of which
# live in this workspace. Everything unlisted is the portal. render() FAILS if a derived edge ever
# joins game↔portal directly: the diagram would then be exposing product conflation.
GAME = {"formula", "race-sim", "formula-postgres", "paddock", "paddock-postgres"}
KERNEL = {"security", "idp", "postgres", "email", "sms", "push", "mailpit"}


def product_of(name: str) -> str:
    if name in GAME:
        return "game"
    if name in KERNEL:
        return "kernel"
    return "portal"

# left out of the diagrams: they watch or set up the system and are no part of it
OBSERVABILITY = {"prometheus", "grafana", "loki", "promtail", "tempo", "cadvisor", "node-exporter",
                 "adminer", "kafka-topics-init"}

# ---------------------------------------------------------------- derivation

def short(name: str) -> str:
    return name.replace("microservice-", "")


def node_id(name: str) -> str:
    return short(name).replace("-", "_")


def load_compose():
    services = {}
    for file in COMPOSE_FILES:
        services.update(yaml.safe_load(file.read_text())["services"])
    return services


def host_ports(services):
    """Published port -> service: services dial each other through host.docker.internal."""
    ports = {}
    for name, spec in services.items():
        for mapping in spec.get("ports") or []:
            ports[str(mapping).split(":")[-2]] = name
    return ports


def derive_sync_edges(services):
    """(src, dst, label) edges from service-to-service env URLs; datastore edges separately."""
    names = set(services)
    published = host_ports(services)
    sync, stores, kafka_attached = [], [], set()
    for svc, spec in services.items():
        if svc in OBSERVABILITY:
            continue
        env = spec.get("environment") or {}
        seen_pairs = set()
        for key, val in env.items():
            sval = str(val)
            if key.startswith(("OTEL_", "JAVA_TOOL_OPTIONS")):
                continue  # observability wiring, collapsed out of the container view
            if key == "KAFKA_BOOTSTRAP_SERVERS":
                kafka_attached.add(svc)
                continue
            m = re.search(r"(?:^|://)([a-z0-9.-]+):(\d+)", sval)
            target = None
            if m and m.group(1) == "host.docker.internal":
                target = published.get(m.group(2))
            elif m and m.group(1) in names:
                target = m.group(1)
            elif key == "QUARKUS_MAILER_HOST" and sval in names:
                target = sval
            elif key == "DB_HOST" and sval in names:
                target = sval
            if not target or target == svc:
                continue
            label = EDGE_LABELS.get(key) or ("OIDC code exchange" if OIDC_KEY.search(key) else key)
            kind = "store" if target.endswith("postgres") or target in ("postgres", "minio") else "sync"
            if kind == "store":
                stores.append((svc, target, label))
            elif (svc, target, label) not in seen_pairs:
                seen_pairs.add((svc, target, label))
                sync.append((svc, target, label))
    # mailpit is a dev stand-in for real SMTP — keep it with the stores/edges it serves
    return sync, stores, sorted(kafka_attached)


def load_pacts():
    contracts = []
    files = [f for w in WORKSPACES for depth in ("*", "*/*") for f in glob(str(w / depth / "pacts*" / "*.json"))]
    for f in sorted(files):
        d = json.loads(Path(f).read_text())
        kind = "message" if "messages" in d else "http"
        descriptions = [m["description"] for m in d.get("messages", [])] + [
            f"{i['request']['method']} {i['request']['path']}" for i in d.get("interactions", [])
        ]
        contracts.append({
            "consumer": d["consumer"]["name"],
            "provider": d["provider"]["name"],
            "kind": kind,
            "descriptions": descriptions,
            "file": str(Path(f).relative_to(ROOT.parent)),
        })
    return contracts


def derive_async_edges(contracts):
    """(producer, topic, consumer, n_shapes, pact) — direction comes from message pacts."""
    edges = {}
    for c in contracts:
        if c["kind"] != "message":
            continue
        producer, consumer = c["provider"], c["consumer"]
        for desc in c["descriptions"]:
            key = (short(producer), topic_for(desc, producer), short(consumer))
            edges.setdefault(key, {"n": 0, "pact": True})["n"] += 1
    for producer, consumer, topic, label in EXTRA_ASYNC:
        edges[(producer, topic, consumer)] = {"n": 1, "pact": False, "label": label}
    return edges


# ---------------------------------------------------------------- rendering

def render(services, sync, stores, kafka_attached, contracts, async_edges):
    lines = []
    w = lines.append
    w("# Architecture — C4 diagrams (generated)")
    w("")
    w("> **DO NOT EDIT BY HAND.** Generated by `./build_c4.py` from two sources of truth:")
    w("> the compose files of the three workspaces (the runtime topology: HTTP edges, datastores, who")
    w("> sits on Kafka) and their committed pacts (event direction and semantics, HTTP contracts).")
    w("> Stack changed → run `python3 build_c4.py` and the diagrams catch up on their own.")
    w("")

    # ---- C1
    # The owner's verdict (2026-07-11): the workspace ships TWO products, not one — the
    # social portal and the F1 game are SEPARATE beings that only share identity (and this
    # dev compose). The compose edges agree: formula talks to race-sim, security and its
    # own Postgres — never to memes/comments/Kafka. "paddock" is the GAME's hub (2026-07-12).
    w("## C1 — system context")
    w("")
    w("**Two products, not one** (the owner's verdict, 2026-07-11): the social portal"
      " and the F1 game are separate beings. They share ONLY THE KERNEL (one account + MFA, and"
      " the e-mail/SMS/push channels) and one dev compose project; the game has not a single edge to memes/comments/Kafka, and"
      " in production it ships separately (hosting/ per league).")
    w("")
    w("```mermaid")
    w("flowchart LR")
    w('  member(["👤 User<br/>(guest / member / moderator / admin)"])')
    w('  subgraph portfolio ["Two products on shared accounts"]')
    w('    portal["The social PORTAL:<br/>meme gallery, comments, favourites"]')
    w('    game["The F1 GAME (a separate being):<br/>manager + authoritative simulation,<br/>private leagues / group servers,<br/>the paddock hub (servers/people/events)"]')
    w('    idp["Shared identity:<br/>accounts + MFA<br/>(microservice-security)"]')
    w("  end")
    w('  oauth["External OIDC providers<br/>(Google/GitHub… — in dev: the idp stub)"]')
    w('  smtp["A real SMTP server<br/>(in dev: Mailpit)"]')
    w("  member -->|browser / PWA| portal")
    w("  member -->|browser / PWA / mobile app| game")
    w("  portal -->|one token| idp")
    w("  game -->|one token| idp")
    w("  idp -->|federated sign-in| oauth")
    w("  idp -->|transactional account mail| smtp")
    w("```")
    w("")

    # ---- C2 sync
    w("## C2 — containers: synchronous edges (HTTP) and datastores")
    w("")
    w("Service→service edges are derived from the environment variables in the compose files;")
    w("the label = the intent of the call. **The product boundary is a generator invariant**: the")
    w("only edges leaving the GAME lead to the shared kernel — should a game↔portal edge ever")
    w("appear, `build_c4.py` aborts with an error instead of drawing it. Observability")
    w("(Prometheus/Grafana/Loki/Promtail/Tempo) is deliberately collapsed — it sees every")
    w("container and would be spaghetti on the diagram.")
    w("")
    # the invariant check: a derived edge joining the game directly to the portal means the
    # products got conflated in compose — fail loudly instead of drawing it
    for src, dst, label in sync + stores:
        if {product_of(src), product_of(dst)} == {"game", "portal"}:
            raise SystemExit(
                f"PRODUCT BOUNDARY VIOLATED: {src} -> {dst} ({label}) joins the F1 game "
                f"to the portal — the two products may share the kernel only (CLAUDE.md)")
    w("```mermaid")
    w("flowchart LR")
    w('  browser(["👤 Browser"])')
    app_services = [s for s in services
                    if s not in OBSERVABILITY and "postgres" not in s
                    and s not in ("kafka", "mailpit", "minio")]
    store_targets = sorted({t for _, t, _ in stores})
    # stores render INSIDE their product group next to their owner (one big stores cluster
    # drags every database away from its service and the layout degenerates)
    all_nodes = sorted(app_services) + store_targets + ["mailpit"]
    groups = [
        ("portal", "The social PORTAL"),
        ("kernel", "The shared KERNEL: identity and the notification channels"),
        ("game", "The F1 GAME — a separate product"),
    ]
    for gid, gtitle in groups:
        w(f'  subgraph {gid} ["{gtitle}"]')
        for n in all_nodes:
            if product_of(n) != gid:
                continue
            if n in store_targets:
                w(f'    {node_id(n)}[("{n}")]')
            elif n == "mailpit":
                w('    mailpit["mailpit (dev SMTP)"]')
            else:
                flavour = FLAVOURS.get(n, "")
                label = f"{n}<br/><i>{flavour}</i>" if flavour else n
                w(f'    {node_id(n)}["{label}"]')
        w("  end")
    for target, label in BROWSER_EDGES:
        if target in services:
            w(f'  browser -->|"{label}"| {node_id(target)}')
    for src, dst, label in sync:
        w(f'  {node_id(src)} -->|"{label}"| {node_id(dst)}')
    for src, dst, label in stores:
        w(f'  {node_id(src)} --> {node_id(dst)}')
    w("```")
    w("")
    w("Notes not derivable from env vars (curated in the script): the browser edges;")
    w("`race-sim` has no host port (only formula talks to it);")
    w("the portal's page reaches every service through portal-ui, under one origin.")
    w("Calls through `host.docker.internal:<port>` are drawn to the service that publishes the port.")
    w("")

    # ---- C2 async
    w("## C2 — containers: the event backbone (Kafka)")
    w("")
    w("Flow directions come from the **message pacts** (producer = the pact's provider) — which")
    w("the compose files cannot know (env only says \"sits on Kafka\"). 📜 = an edge pinned by")
    w("a contract, ×N = the number of message shapes in the pact.")
    w("")
    w("```mermaid")
    w("flowchart LR")
    w('  kafka{{"Apache Kafka — event backbone"}}')
    # a service can sit on both sides of the backbone (security produces commands AND consumes
    # confirmations) — one node per side keeps the flow strictly left→right and the labels apart
    producers = sorted({p for (p, _, _) in async_edges})
    consumers = sorted({c for (_, _, c) in async_edges})
    for n in producers:
        w(f'  p_{node_id(n)}["{n}"]')
    for n in consumers:
        w(f'  c_{node_id(n)}["{n}"]')
    produced = set()
    for (producer, topic, consumer), meta in sorted(async_edges.items()):
        mark = "📜" if meta["pact"] else "(no pact)"
        label = meta.get("label") or f'×{meta["n"]}'
        if (producer, topic) not in produced:
            produced.add((producer, topic))
            w(f'  p_{node_id(producer)} -.->|"{topic}"| kafka')
        w(f'  kafka -.->|"{topic} {label} {mark}"| c_{node_id(consumer)}')
    w("```")
    w("")
    w("(A service can stand on both sides of the backbone — offboarding consumes the fact and")
    w("the confirmations while producing the commands and the verdicts — hence it appears on")
    w("the left and on the right.)")
    w("")
    game_on_kafka = [s for s in kafka_attached if product_of(short(s)) == "game"]
    if game_on_kafka:
        raise SystemExit(
            f"PRODUCT BOUNDARY VIOLATED: {game_on_kafka} (the F1 game) attached to Kafka — "
            f"the backbone belongs to the portal+identity (CLAUDE.md)")
    attached = ", ".join(short(s) for s in kafka_attached)
    w(f"Sitting on Kafka (env `KAFKA_BOOTSTRAP_SERVERS`): {attached}. **The F1 game has not")
    w("a single edge here** — the event backbone belongs to the portal and identity (separate")
    w("products; the generator enforces this hard).")
    w("")

    # ---- contract coverage table
    w("## Contract coverage (Pact)")
    w("")
    w("| Consumer | Producer/Provider | Kind | Interactions | Pact file |")
    w("|---|---|---|---|---|")
    for c in contracts:
        uniq = []
        for d in c["descriptions"]:
            n = c["descriptions"].count(d)
            entry = f"{d} (×{n})" if n > 1 else d
            if entry not in uniq:
                uniq.append(entry)
        descs = "; ".join(uniq)
        w(f"| {short(c['consumer'])} | {short(c['provider'])} | {c['kind']} | {descs} | `{c['file']}` |")
    w("")
    w("Gaps visible from this table (as of generation): paddock (the email/sms/push fan-out),")
    w("formula↔race-sim and memes→image-encoder have no pacts — those edges come from compose alone.")
    w("")
    w("---")
    w("*Generated by `build_c4.py`. C1 and the \"curated\" entries live in the script —*")
    w("*change them there, not here.*")
    return "\n".join(lines) + "\n"


def main():
    services = load_compose()
    sync, stores, kafka_attached = derive_sync_edges(services)
    contracts = load_pacts()
    async_edges = derive_async_edges(contracts)
    OUT.write_text(render(services, sync, stores, kafka_attached, contracts, async_edges))
    print(f"wrote {OUT.relative_to(ROOT)}: {len(sync)} sync edges, {len(stores)} store edges, "
          f"{len(async_edges)} async edges, {len(contracts)} pacts")


if __name__ == "__main__":
    main()
