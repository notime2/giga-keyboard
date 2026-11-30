#!/usr/bin/env python3
"""Convert FUTO test-split rows and published QWERTY geometry to TSV; retain only word/points."""
import json
import sys
import re

layout=json.load(open(sys.argv[1],encoding='utf-8'))
for k in layout['keys']:
    print('K',k['letter'],k['cx'],k['cy'],sep='\t')
for name in sys.argv[2:]:
    for entry in json.load(open(name,encoding='utf-8'))['rows']:
        row=entry['row']
        word=row['word'].strip(".,!?;:").lower()
        data=row['data']
        if (row['orientation']!='portrait-primary' or row['potentially_invalid_sentence']
            or not re.fullmatch(r'[a-z]{2,20}',word) or len(data)<3):
            continue
        trace=[]
        for p in data:
            if 'x' in p and 'y' in p:
                trace.extend((f"{p['x']:.5f}",f"{p['y']:.5f}"))
        if len(trace)>=6:
            print('W',word,row['canvas_height']/row['canvas_width'],*trace,sep='\t')
