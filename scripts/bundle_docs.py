import os
import re
import sys

# Ensure UTF-8 output on Windows console
if hasattr(sys.stdout, 'reconfigure'):
    try:
        sys.stdout.reconfigure(encoding='utf-8', errors='replace')
    except Exception:
        pass

def slugify_gh(title):
    # Strip markdown images and links to match GitHub anchor generation
    clean_title = re.sub(r'\[!\[.*?\]\(.*?\)\]\(.*?\)', '', title)
    clean_title = re.sub(r'!\[.*?\]\(.*?\)', '', clean_title)
    clean_title = re.sub(r'\[(.*?)\]\(.*?\)', r'\1', clean_title)
    slug = clean_title.lower().strip()
    slug = re.sub(r'[^\w\s-]', '', slug)
    slug = re.sub(r'\s', '-', slug)
    return slug

def make_doc_id(rel_path):
    slug = rel_path.replace('\\', '/').replace('/', '-').lower()
    return f"doc-{slug}"

def planning_chapters(base_dir):
    # Private sprint files live under docs/sprints and are gitignored.
    # Discover them here so this tracked script does not list their names.
    sprint_dir = os.path.join(base_dir, 'docs', 'sprints')
    if not os.path.isdir(sprint_dir):
        return []
    names = []
    for name in os.listdir(sprint_dir):
        if (
            re.fullmatch(r'SPRINT_\d+[A-Z]?\.md', name)
            or re.fullmatch(r'EPIC_[A-Z0-9_]+\.md', name)
            or name == 'DEFERRED_BACKLOG.md'
        ):
            names.append(name)

    def sort_key(name):
        match = re.fullmatch(r'SPRINT_(\d+)([A-Z]?)\.md', name)
        if match:
            return (0, int(match.group(1)), match.group(2), name)
        if name.startswith('EPIC_'):
            return (1, 0, '', name)
        return (2, 0, '', name)

    names.sort(key=sort_key)
    chapters = []
    for name in names:
        title = name
        path = os.path.join(sprint_dir, name)
        with open(path, 'r', encoding='utf-8') as handle:
            for line in handle:
                if line.startswith('# '):
                    title = line[2:].strip()
                    break
        chapters.append((f'docs/sprints/{name}', title))
    return chapters

def generate_bundled_markdown(base_dir, output_path, sync=True):
    # Ensure sprint index and badges are synchronized across TRACE and SPEC files.
    # sync=False (--no-sync) bundles the docs exactly as they are on disk.
    if not sync:
        print("  [Notice] Pre-bundle sync skipped (--no-sync)")
    try:
        if not sync:
            raise StopIteration
        sys.path.insert(0, os.path.dirname(__file__))
        # SPEC -> TRACE first. Everything below reads TRACE, and link_requirement_ids()
        # writes what it reads back into the spec files: running it before the TRACE table
        # is regenerated silently reverts a status edit made in a SPEC.
        from sync_trace_badges import (
            generate_trace_from_spec,
            parse_trace,
            update_trace_file,
            update_spec_files,
            update_sprints_file,
        )
        generate_trace_from_spec()

        from generate_sprints_index import generate_sprints_index
        generate_sprints_index()

        req_data = parse_trace()
        update_trace_file(req_data)
        update_spec_files(req_data)
        update_sprints_file(req_data)
    except StopIteration:
        pass
    except Exception as e:
        print(f"  [Notice] Pre-bundle sync: {e}")

    bundle_manifest = [
        ('README.md', 'System Overview, BLUF, Architecture Topology & Component Licensing Map'),
        ('LICENSE', 'Platform GPL-3 License'),
        ('THIRD_PARTY_NOTICES.md', 'Third-Party Component Notices'),
        ('NOTICE.txt', 'Qualcomm Notice'),
        ('docs/spec/SPEC_MAIN.md', 'Master Architectural Specification & 32-Requirement Master Registry'),
        ('docs/spec/SPEC_SEC.md', 'Security, Zero-Internet Daemon Boundary, Calling App UID Auth & Isolation'),
        ('docs/spec/SPEC_IPC.md', '4-Lane High-Throughput IPC Transport (Control, Pipes, Ashmem, Audio)'),
        ('docs/spec/SPEC_ENG.md', 'Native Engines, SM8750 Benchmarks, Memory Staging & Streaming TTS Budget'),
    ('docs/spec/SPEC_RUNTIME.md', 'Runtime Process & Scheduling: Private Worker, Priority Scheduler, Wake Locks & Watchdog'),
        ('docs/spec/SPEC_TTS.md', 'Neural Speech Synthesis (TTS): Tokenization Invariants, OOV Safeguards & Persona Profiles'),
        ('docs/spec/SPEC_STT.md', 'On-Device Speech-to-Text (STT): Streaming Sherpa Runtimes, Tokenization & Latency Budgets'),
        ('docs/spec/SPEC_VOICE.md', 'Full-Duplex VoIP Audio Architecture, Hardware AEC, Barge-In & State Machine'),
        ('docs/spec/SPEC_INSPECTOR.md', 'Multi-Level Conversation Inspector, Latency Profiling & Retention Governance'),
        ('docs/spec/SPEC_IMAGE.md', 'On-Device Image Generation & Diffusion: Hexagon NPU Runtime & Memory Staging'),
        ('docs/spec/SPEC_VISION.md', 'On-Device Vision Understanding, Multimodal Projectors & Frame Transport'),
        ('docs/spec/SPEC_AST.md', 'Model Asset Storage (SAF), Metadata Sidecars, Recipes & Model Catalog'),
        ('docs/spec/SPEC_SPOKE.md', 'Spoke UX, Branching Trees, Inspector, Full-Duplex AEC & Audio Retention'),
    ('docs/spec/SPEC_INFRA.md', 'Infrastructure & Hygiene: Build/CI, Submodule Governance, Toolchain & Code Hygiene Sweeps'),
        ('docs/spec/SPEC_ACT.md', 'Agentic Action Harness Sandbox, Floating HUD & Input Injection'),
        ('docs/spec/SPEC_GAP.md', 'Architectural Divergence & Technical Debt Backlog (CURRENT_BAD vs IDEAL)'),
        ('docs/TRACE.md', 'Requirements Traceability Matrix (32 Requirements & 84 Citations)'),
        ('docs/TESTING.md', 'Verification Matrix, ADB Broadcast Commands & SM8750 Benchmarks'),
        ('docs/DEVICE_DEPLOY.md', 'Device Deployment, 16KB ELF Alignment, Keystore Signing & Troubleshooting'),
        ('docs/MODEL_GUIDE.md', 'Model Starter Pack Acquisition, 1-Click HuggingFace Links & Formats'),
        ('docs/releases.md', 'Release Signing, Google Play Publishing & In-App Updates'),
        ('CONTRIBUTING.md', 'Contributing Guide, Build Prerequisites & CLA'),
        ('docs/ROADMAP.md', 'Phased Engineering Roadmap, Priority Tiers & Backlog Phases 1–11'),
        ('docs/IMAGE_ROADMAP.md', 'Image runtime choice, model roster, memory staging, and phased proof'),
        ('docs/SPRINTS.md', 'Master Sprint Index, Roadmaps & Milestone Execution Schedule'),
    ]
    bundle_manifest.extend(planning_chapters(base_dir))
    bundle_manifest.extend([
        ('IN_PROGRESS.md', 'Active Sprint Execution Status & Live Voice STT Architecture Pivot'),
        ('SECURITY.md', 'Security Policy, Boundary Architecture & Vulnerability Reporting'),
        ('AGENTS.md', 'Multi-Project Guidelines & Cross-Repository Synchronization Rules')
    ])

    manifest_files = [item[0] for item in bundle_manifest]
    manifest_set = set(manifest_files)

    sections = []
    
    # Table of Contents Header with prominent DO NOT EDIT banner
    toc_lines = [
        "<!-- ============================================================================== -->",
        "<!-- AUTO-GENERATED FILE — DO NOT EDIT DIRECTLY!                                    -->",
        "<!-- Generated by: scripts/bundle_docs.py                                           -->",
        "<!-- Any manual edits here will be overwritten on the next documentation bundle.    -->",
        "<!-- Edit source files in docs/ and run: python scripts/bundle_docs.py              -->",
        "<!-- ============================================================================== -->",
        "",
        "# BindX Platform — Complete Consolidated Documentation Suite",
        "",
        "> [!WARNING]",
        "> **DO NOT EDIT THIS BUNDLE DIRECTLY.**  ",
        "> This single-file document is automatically generated by `scripts/bundle_docs.py` to provide a consolidated snapshot for Gemini / LLM ingestion. Any manual modifications here will be destroyed when the documentation bundle is regenerated. Edit individual source files in `docs/` instead.",
        "",
        "> **Navigation:** Every document chapter and cross-reference has been re-anchored as an internal Markdown anchor. Use the Master Table of Contents below or click any in-text link to navigate instantly within this file.",
        "",
        "---",
        "",
        '<a id="master-table-of-contents" name="master-table-of-contents"></a>',
        "## Master Table of Contents",
        "",
        "| Chapter | Document Source Path | Primary Architectural Scope |",
        "| :---: | :--- | :--- |"
    ]

    for i, (rel_path, desc) in enumerate(bundle_manifest, 1):
        doc_id = make_doc_id(rel_path)
        toc_lines.append(f"| **{i:02d}** | [`{rel_path}`](#{doc_id}) | {desc} |")

    toc_lines.append("\n---\n")
    sections.append("\n".join(toc_lines))

    # Planning links use #L<line> so the editor selects the spec line. Inside
    # this single file that source line number is wrong, so map it back to the
    # req- anchor that lives on the definition line or the anchor line under a heading.
    line_cache = {}

    def anchor_for_line_fragment(rel_path, line_no, link_text):
        if rel_path not in line_cache:
            abs_path = os.path.join(base_dir, rel_path.replace('/', os.sep))
            try:
                with open(abs_path, 'r', encoding='utf-8', errors='ignore') as handle:
                    line_cache[rel_path] = handle.read().splitlines()
            except OSError:
                line_cache[rel_path] = []
        lines = line_cache[rel_path]
        index = line_no - 1
        if index < 0 or index >= len(lines):
            return None

        def ids_in(text):
            return re.findall(r'id="(req-[a-z0-9-]+)"', text)

        found = ids_in(lines[index])
        if (
            not found
            and index + 1 < len(lines)
            and re.fullmatch(
                r'(?:<a id="req-[a-z0-9-]+" name="req-[a-z0-9-]+"></a>\s*)+',
                lines[index + 1].strip(),
            )
        ):
            found = ids_in(lines[index + 1])
        if not found:
            return None
        named = re.search(r'([A-Z][A-Z0-9]*-\d+(?:\.\d+)*)', link_text or '')
        if named:
            wanted = 'req-' + named.group(1).lower().replace('.', '-')
            if wanted in found:
                return wanted
        if len(found) == 1:
            return found[0]
        return None

    # Process each document
    for rel_path, desc in bundle_manifest:
        abs_path = os.path.join(base_dir, rel_path)
        with open(abs_path, 'r', encoding='utf-8', errors='ignore') as f:
            content = f.read()

        doc_id = make_doc_id(rel_path)
        doc_dir = os.path.dirname(rel_path)

        # 1. Re-anchor internal citations so they don't collide across documents:
        # e.g. [cite: [1](#cite-1)] -> [cite: [1](#cite-{doc_id}-1)]
        # and <a id="cite-1" name="cite-1"></a> -> <a id="cite-{doc_id}-1" name="cite-{doc_id}-1"></a>
        content = re.sub(
            r'#cite-(\d+)',
            rf'#cite-{doc_id}-\1',
            content
        )
        content = re.sub(
            r'<a id="cite-(\d+)"(?:\s+name="cite-\1")?><\/a>',
            rf'<a id="cite-{doc_id}-\1" name="cite-{doc_id}-\1"></a>',
            content
        )

        # 2. Rewrite cross-document and local markdown links: [text](target)
        def resolve_target(target, link_text=''):
            if target.startswith(('http://', 'https://', 'mailto:', 'tel:', 'data:')):
                return target

            if target.startswith('#'):
                return target

            # Parse target file and anchor
            if '#' in target:
                target_file, target_anchor = target.split('#', 1)
            else:
                target_file, target_anchor = target, None

            # Normalize target file path relative to current doc_dir
            target_norm = os.path.normpath(os.path.join(doc_dir, target_file)).replace('\\', '/')

            if target_norm in manifest_set:
                target_doc_id = make_doc_id(target_norm)
                if target_anchor:
                    line_match = re.fullmatch(r'L(\d+)', target_anchor, re.IGNORECASE)
                    if line_match:
                        req_anchor = anchor_for_line_fragment(
                            target_norm, int(line_match.group(1)), link_text
                        )
                        if req_anchor:
                            return f'#{req_anchor}'
                    if target_anchor.startswith('cite-'):
                        c_num = target_anchor.split('-')[-1]
                        return f'#cite-{target_doc_id}-{c_num}'
                    else:
                        return f'#{target_anchor}'
                else:
                    return f'#{target_doc_id}'

            return target

        # Pass 2a: Rewrite linked images: [![alt](img_url)](target)
        def rewrite_image_link(m):
            img_part = m.group(1)
            target = m.group(2).strip()
            new_target = resolve_target(target)
            return f'[{img_part}]({new_target})'

        content = re.sub(r'\[(!\[[^\]]*\]\([^)]+\))\]\(([^)]+)\)', rewrite_image_link, content)

        # Pass 2b: Rewrite standard links: [text](target)
        def rewrite_standard_link(m):
            link_text = m.group(1)
            target = m.group(2).strip()
            new_target = resolve_target(target, link_text)
            return f'[{link_text}]({new_target})'

        rewritten_content = re.sub(r'(?<!\!)\[([^\]]+)\]\(([^)]+)\)', rewrite_standard_link, content)

        # Build chapter section with prominent navigation banner
        chapter_header = [
            "",
            "---",
            "",
            f'<a id="{doc_id}" name="{doc_id}"></a>',
            f"# 📄 Chapter: `{rel_path}`",
            f"> **Scope:** {desc}  ",
            f"> [⬆ Back to Master Table of Contents](#master-table-of-contents)",
            "",
            "---",
            ""
        ]

        sections.append("\n".join(chapter_header) + "\n" + rewritten_content.strip() + "\n")

    # Combine all sections
    full_bundle = "\n\n".join(sections)

    with open(output_path, 'w', encoding='utf-8') as out_f:
        out_f.write(full_bundle)

    file_size_kb = len(full_bundle.encode('utf-8')) / 1024
    total_lines = len(full_bundle.splitlines())

    print(f"============================================================")
    print(f"  BindX Documentation Bundle Generated Successfully")
    print(f"============================================================")
    print(f"  Output Path:    {output_path}")
    print(f"  Total Chapters: {len(bundle_manifest)}")
    print(f"  Total Lines:    {total_lines}")
    print(f"  Total Size:     {file_size_kb:.1f} KB")
    print(f"------------------------------------------------------------")

    # Automated link & anchor verification on generated bundle
    verify_bundle_links(full_bundle, output_path)

def verify_bundle_links(content, file_label):
    print(f"  Verifying internal link & anchor integrity...")
    anchors = set(re.findall(r'id=[\"\']([^\"\']+)[\"\']', content) + re.findall(r'name=[\"\']([^\"\']+)[\"\']', content))

    for h in re.findall(r'^(#+)\s+(.+)$', content, re.MULTILINE):
        title = h[1].strip()
        slug_gh = slugify_gh(title)
        anchors.add(slug_gh)  # exact GitHub slug only; collapsed-dash links are unresolved

    links = re.findall(r'(?<!\!)\[([^\]]+)\]\(([^)]+)\)', content)
    total_internal = 0
    broken = []

    for text, target in links:
        target = target.strip()
        if target.startswith(('http://', 'https://', 'mailto:', 'tel:')):
            continue
        if target.startswith('../'):
            # external repo link (e.g. ../bindx-open)
            continue

        total_internal += 1
        if target.startswith('#'):
            a = target[1:]
            if a not in anchors:
                broken.append((text, target))
        else:
            broken.append((text, target))

    print(f"  Checked {total_internal} internal links against {len(anchors)} registered anchors.")
    if broken:
        print(f"  [ERROR] FOUND {len(broken)} UNRESOLVED LINKS:")
        for t, tg in broken[:5]:
            print(f"     [{t[:30]}] -> {tg}")
        sys.exit(1)
    else:
        print(f"  [OK] ALL {total_internal} INTERNAL LINKS & ANCHORS VERIFIED 100% OK!")
    print(f"============================================================\n")

if __name__ == '__main__':
    base_dir = os.path.normpath(os.path.join(os.path.dirname(__file__), '..'))
    out_file = os.path.join(base_dir, 'BINDX_ALL_DOCS.md')
    args = [a for a in sys.argv[1:] if a != '--no-sync']
    if args:
        out_file = os.path.abspath(args[0])
    generate_bundled_markdown(base_dir, out_file, sync='--no-sync' not in sys.argv[1:])
