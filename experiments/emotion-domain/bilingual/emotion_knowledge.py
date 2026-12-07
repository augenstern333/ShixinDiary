"""Match event cues to appraisals and use them as bounded evidence for the classifier."""

from dataclasses import dataclass
import json
import math
from pathlib import Path
import re


QUOTED = re.compile(r'"[^"\n]*"|“[^”\n]*”|‘[^’\n]*’|「[^」\n]*」|『[^』\n]*』')
CLAUSE_END = re.compile(r"[.!?;。！？；\n]+")
NEGATED_ENGLISH = re.compile(
    r"\b(?:never|no longer|not|\w+n['’]t)\b"
    r"(?:\s+(?:really|very|particularly|at all|that|even|feel|felt|be|seem))*\W*$",
    re.IGNORECASE,
)
NEGATED_CHINESE = re.compile(r"(?:没(?:有)?|不|并非|并未|并不|谈不上)(?:觉得|感到|是|怎么|太|很|特别)?$")
REPORT = re.compile(
    r"\b(?:he|she|they|you|(?:my|our|the) \w+)\s+(?:said|told me|wrote|reported|felt|seemed)\b"
    r"|(?:他说|她说|他们说|她告诉我|他告诉我|朋友说|同事说|组员说|她表示|他表示)",
    re.IGNORECASE,
)
OTHER_SUBJECT = re.compile(
    r"\b(?:he|she|they|you|(?:my|our|the) \w+)\s+(?:was|were|is|are|felt|feels|became|looked|seemed)"
    r"(?:\s+(?:so|very|too|really|rather|quite))*\s*$|(?:她|他|他们|朋友|同事)(?:很|特别|挺|真|十分)?$",
    re.IGNORECASE,
)
BACK_TO_AUTHOR = re.compile(r"(?:[,，]|\bbut\b|\byet\b|但是|而|可)\s*(?:i\b|我)", re.IGNORECASE)


@dataclass(frozen=True)
class Evidence:
    label: str
    appraisal: str
    concept: str
    strength: float


@dataclass(frozen=True)
class GraphSettings:
    weight: float
    max_margin: float
    min_model_support: float

    def __post_init__(self):
        if not all(math.isfinite(value) and 0 <= value <= 1
                   for value in (self.weight, self.max_margin, self.min_model_support)):
            raise ValueError("Invalid emotion graph settings")


class EmotionKnowledge:
    def __init__(self, path, labels):
        graph = json.loads(Path(path).read_text(encoding="utf-8"))
        appraisals = graph["appraisals"]
        self.concepts = []
        ids = set()
        for concept, appraisal, strength, english, chinese in graph["concepts"]:
            label = appraisals[appraisal]
            if label not in labels or not 0 < strength <= 1 or concept in ids:
                raise ValueError(f"Invalid emotion concept {concept}")
            ids.add(concept)
            pattern = re.compile("|".join(f"(?:{cue})" for cue in english + chinese), re.IGNORECASE)
            self.concepts.append((Evidence(label, appraisal, concept, strength), pattern))

    def evidence(self, text):
        strongest = {}
        for clause in CLAUSE_END.split(QUOTED.sub(" ", text)):
            for evidence, pattern in self.concepts:
                for match in pattern.finditer(clause):
                    before = clause[:match.start()]
                    report = list(REPORT.finditer(before))
                    if report and not BACK_TO_AUTHOR.search(before[report[-1].end():]):
                        continue
                    if NEGATED_ENGLISH.search(before) or NEGATED_CHINESE.search(before) or OTHER_SUBJECT.search(before):
                        continue
                    previous = strongest.get(evidence.label)
                    if previous is None or previous.strength < evidence.strength:
                        strongest[evidence.label] = evidence
                    break
        ranked = sorted(strongest.values(), key=lambda candidate: candidate.strength, reverse=True)
        if not ranked or (len(ranked) > 1 and ranked[0].strength - ranked[1].strength < 0.22):
            return None
        return ranked[0]


def reweight(scores, labels, baseline, evidence, settings):
    if evidence is None or settings.weight == 0 or baseline in (evidence.label, "no_clear_emotion"):
        return scores
    target = labels.index(evidence.label)
    if scores[target] < settings.min_model_support:
        return scores
    first, second = sorted(scores, reverse=True)[:2]
    if baseline != "uncertain" and first - second > settings.max_margin:
        return scores
    weight = settings.weight * evidence.strength
    out = [value * (1 - weight) for value in scores]
    out[target] += weight
    return out
