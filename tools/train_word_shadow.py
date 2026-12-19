"""Build the debug-only Sense word trigram probe from the frozen, attributed train split."""
from collections import Counter
import hashlib
import json
from pathlib import Path
import struct
import sys

from audit_sentence_corpus import sha256
from layered_lexicon import project_base
from train_association_model import dictionary_words, Segmenter
from train_character_lm import read_partition

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'ime-service/src/main/assets'
OUT = ROOT / 'ime-service/src/debug/assets'


def train(directory):
    refs = json.loads((ASSETS / 'association_words_notice.json').read_text('utf-8'))
    manifest = json.loads((directory / 'corpus.json').read_text('utf-8'))
    if (sha256(directory / 'train.jsonl') != refs['trainingPartition']['sha256']
            or sha256(ASSETS / 'pinyin_character_lm_attribution.tsv') != refs['attribution']['sha256']):
        raise ValueError('Unexpected training source or contributor index')
    train_rows = read_partition(directory, manifest, 'train')
    base = project_base((ASSETS / 'pinyin_lexicon.bin').read_bytes())
    if hashlib.sha256(base).hexdigest() != refs['dictionaryDependency']['sha256']:
        raise ValueError('Unexpected segmentation dictionary')
    segment = Segmenter(dictionary_words(base))
    sentences = [segment.units(text) for row in train_rows for text in row['segments']]
    counts = Counter(word for sentence in sentences for word in sentence)
    # 0 = unknown, 1 = boundary before sentence, 2 = boundary after sentence.
    words = sorted((s for s, n in counts.items() if n >= 2), key=lambda s: (-counts[s], s))[:16000]
    ids = {s: i + 3 for i, s in enumerate(words)}
    unigram, bigram, trigram = Counter(), Counter(), Counter()
    for sentence in sentences:
        a = b = 1
        for c in [ids.get(w, 0) for w in sentence] + [2]:
            unigram[c] += 1
            bigram[(b << 16) | c] += 1
            trigram[(a << 32) | (b << 16) | c] += 1
            a, b = b, c
    # Keep repeated transitions. Pruned probability mass backs off to the shorter history.
    out = bytearray(struct.pack('>4sII', b'SWT1', len(words)+3, sum(unigram.values())))
    for i, word in enumerate(['', '', ''] + words):
        data = word.encode('utf-8')
        out.extend(struct.pack('>BI', len(data), unigram[i]))
        out.extend(data)
    table_sizes = []
    for table in (bigram, trigram):
        kept = sorted((k, v) for k, v in table.items() if v >= 2)
        table_sizes.append(len(kept))
        out.extend(struct.pack('>I', len(kept)))
        for k, v in kept:
            out.extend(struct.pack('>QI', k, v))
    if len(out) > 2 * 1024 * 1024:
        raise ValueError('Debug model exceeds the memory budget')
    OUT.mkdir(exist_ok=True, parents=True)
    (OUT / 'pinyin_word_shadow.swt').write_bytes(out)
    notice = dict(
        title='Sense debug-only word trigram shadow model', license=refs['sourceAttributionLicense'],
        licenseUrl=refs['sourceLicenseUrl'], authors=refs['authors'], attribution=refs['attribution'],
        sourceSentenceUrlTemplate=refs['sourceSentenceUrlTemplate'], source=refs['source'],
        trainingPartition=refs['trainingPartition'], dictionaryDependency=refs['dictionaryDependency'],
        transformation='Existing grouped Han train split; SPLX unigram Viterbi; top 16000 repeated words; '
                       'bigram and trigram counts >= 2. No evaluation data used for fitting.',
        rebuild='python tools/train_word_shadow.py .artifacts/input-quality/lm-corpus-v1',
        vocabulary=len(words), transitions=table_sizes, bytes=len(out),
        sha256=hashlib.sha256(out).hexdigest())
    (OUT / 'pinyin_word_shadow_notice.json').write_bytes(
        (json.dumps(notice, indent=2, ensure_ascii=False) + '\n').encode('utf-8'))
    print(len(words), table_sizes, len(out), notice['sha256'])


if __name__ == '__main__':
    train(Path(sys.argv[1]))
