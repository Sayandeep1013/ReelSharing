import Link from "next/link";
import { Fragment } from "react";

// The chat's text rules, as on the phone (ChatText.java): the small part of Markdown models use,
// labels like "Not in the reel:", and [1] linking to the save it stands for.

const LABELS = /^[*_#\s]*(Not in the reels?|Not in your saves|From the web)\s*:[*_]*\s*/i;
const BULLET = /^(\s*)[-*•]\s+/;
const INLINE = /\*\*(.+?)\*\*|\[(\d+(?:, \d+)*)]|`([^`]+)`/g;
// Built from a string: lookbehind is newer than the TypeScript target, though every browser the site supports has it.
const ITALIC = new RegExp("(?<![*\\w])\\*(?![*\\s])([^*]+)(?<!\\s)\\*(?![*\\w])", "g");
const RULER = /^\|?[\s:|-]*-{3,}[\s:|-]*$/;
const LIVE_REF = / ?\[S\d[^\]\n]*(?:]|$)| ?\[S?$/g;

/** Text as it arrives: its save references aren't numbered yet, so they are left out. */
export function liveText(soFar: string) {
  return soFar.replace(LIVE_REF, "");
}

type Save = { id: string; title?: string };

function inline(line: string, saves: Save[], key: string): React.ReactNode[] {
  const out: React.ReactNode[] = [];
  let from = 0;
  let n = 0;
  for (const m of line.matchAll(INLINE)) {
    out.push(line.slice(from, m.index));
    const k = `${key}-${n++}`;
    if (m[1] !== undefined) {
      out.push(<strong key={k} className="font-semibold">{inline(m[1], saves, k)}</strong>);
    } else if (m[2] !== undefined) {
      const numbers = m[2].split(", ");
      out.push(<Fragment key={k}>[{numbers.map((num, i) => {
        const save = saves[Number(num) - 1];
        return (
          <Fragment key={i}>
            {i > 0 && ", "}
            {save && num.length < 4
              ? <Link href={`/note/${save.id}`} className="cite" title={save.title}>{num}</Link>
              : num}
          </Fragment>
        );
      })}]</Fragment>);
    } else {
      out.push(<code key={k} className="font-mono text-[13px] bg-raised rounded px-1">{m[3]}</code>);
    }
    from = (m.index ?? 0) + m[0].length;
  }
  out.push(line.slice(from));
  return out;
}

export default function AnswerText({ text, saves = [] }: { text: string; saves?: Save[] }) {
  const blocks: React.ReactNode[] = [];
  let para: React.ReactNode[] = [];
  let list: React.ReactNode[] = [];
  const flushPara = () => { if (para.length) blocks.push(<p key={`p${blocks.length}`}>{para}</p>); para = []; };
  const flushList = () => { if (list.length) blocks.push(<ul key={`u${blocks.length}`}>{list}</ul>); list = []; };

  text.trim().replace(/\r/g, "").split("\n").forEach((raw, i) => {
    let line = raw;
    if (RULER.test(line.trim())) return;
    const label = line.match(LABELS);
    if (label) {
      flushPara(); flushList();
      blocks.push(<span key={`l${i}`} className="lbl">{label[1]}</span>);
      line = line.slice(label[0].length);
      if (!line.trim()) return;
    }
    if (!line.trim()) { flushPara(); flushList(); return; }
    const row = line.trim();
    if (row.startsWith("|") && row.endsWith("|") && row.length > 2) {
      line = row.slice(1, -1).trim().replace(/\s*\|\s*/g, "  ·  ");
    }
    const heading = /^\s*#{1,4}\s+/.test(line);
    if (heading) line = line.replace(/^\s*#{1,4}\s+/, "").replace(/\*\*/g, "");
    line = line.replace(ITALIC, "$1");
    const bullet = line.match(BULLET);
    if (bullet) {
      flushPara();
      list.push(<li key={i}><span>{inline(line.slice(bullet[0].length), saves, `b${i}`)}</span></li>);
      return;
    }
    flushList();
    const content = inline(line, saves, `t${i}`);
    if (para.length) para.push(<br key={`br${i}`} />);
    para.push(heading ? <strong key={`h${i}`} className="font-semibold">{content}</strong> : <Fragment key={`f${i}`}>{content}</Fragment>);
  });
  flushPara();
  flushList();
  return <>{blocks}</>;
}
