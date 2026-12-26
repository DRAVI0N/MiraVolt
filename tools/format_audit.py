#!/usr/bin/env python3
"""Audit Kotlin .format() string receivers for Java Formatter spec errors.
Catches unescaped literal % (e.g. "80% health ... %.0f".format(x) -> % h)."""
import re, sys, pathlib

root = pathlib.Path(sys.argv[1])
files = sorted(root.rglob("*.kt"))

# tokenise string literals (handling escapes and ${} templates crudely)
def literals(src):
    out=[]; i=0; n=len(src)
    while i<n:
        c=src[i]
        if src.startswith('//',i):
            j=src.find('\n',i); i=n if j<0 else j; continue
        if src.startswith('/*',i):
            j=src.find('*/',i); i=n if j<0 else j+2; continue
        if src.startswith('"""',i):
            j=src.find('"""',i+3); j=n if j<0 else j+3
            out.append((i,j,src[i+3:j-3])); i=j; continue
        if c=='"':
            j=i+1; buf=[]
            while j<n:
                if src[j]=='\\': buf.append(src[j:j+2]); j+=2; continue
                if src[j]=='"': break
                if src[j]=='\n': break
                buf.append(src[j]); j+=1
            out.append((i,min(j+1,n),''.join(buf))); i=j+1; continue
        i+=1
    return out

FLAGS_OK={
 'b':'-<','B':'-<','h':'-<','H':'-<','s':'-<','S':'-<','c':'-<','C':'-<',
 'd':'-+ 0,(<','o':'-#0<','x':'-#0<','X':'-#0<',
 'e':'-#+ 0,(<','E':'-#+ 0,(<','f':'-#+ 0,(<',
 'g':'-+ 0,(<','G':'-+ 0,(<','a':'-#+ 0<','A':'-#+ 0<',
 '%':'-','n':'','t':'-<','T':'-<',
}
PREC_OK=set('bBhHsSeEfgGaA')
SPEC=re.compile(r'%(\d+\$)?([-#+ 0,(<]*)(\d+)?(\.\d+)?([a-zA-Z%])')

def validate(fmt):
    errs=[]; consuming=0; i=0
    # template placeholders: replace ${...} / $name with marker
    fmt2=re.sub(r'\$\{[^}]*\}','\x01',fmt)
    fmt2=re.sub(r'\$[A-Za-z_][A-Za-z0-9_]*','\x01',fmt2)
    while i<len(fmt2):
        if fmt2[i]!='%': i+=1; continue
        m=SPEC.match(fmt2,i)
        if not m:
            errs.append(f"bad % at {i}: ...{fmt2[max(0,i-15):i+15]!r}"); i+=1; continue
        idx,flags,width,prec,conv=m.groups()
        if conv not in FLAGS_OK:
            errs.append(f"unknown conversion %{conv} in {fmt2!r}")
        else:
            for f in flags:
                if f not in FLAGS_OK[conv]:
                    errs.append(f"flag {f!r} mismatch conversion {conv!r} in {fmt2!r}")
            if prec and conv not in PREC_OK:
                errs.append(f"precision not allowed for %{conv} in {fmt2!r}")
            if ('-' in flags or '0' in flags) and not width and conv!='%':
                errs.append(f"flag needs width in {fmt2!r}")
            if conv=='t' or conv=='T':
                pass
        if conv not in '%n' and '<' not in flags and not idx:
            consuming+=1
        elif idx:
            consuming=max(consuming,int(idx[:-1]))
        i=m.end()
    return errs,consuming

problems=[]; checked=0
for f in files:
    src=f.read_text()
    lits=literals(src)
    lit_by_end={e:(s,t) for s,e,t in lits}
    for m in re.finditer(r'\.format\s*\(',src):
        # walk back over string literal / concatenation chain
        pos=m.start(); parts=[]
        while True:
            j=pos
            while j>0 and src[j-1] in ' \t\r\n': j-=1
            if j in lit_by_end:
                s,t=lit_by_end[j]; parts.append((s,t))
                k=s
                while k>0 and src[k-1] in ' \t\r\n': k-=1
                if k>0 and src[k-1]=='+':
                    pos=k-1; continue
                break
            break
        if not parts:
            continue  # SimpleDateFormat etc.
        parts.reverse()
        # Kotlin: "a" + "b".format(x) formats ONLY b. Earlier parts are
        # literal display text; a % spec there shows raw (real bug class).
        fmt=parts[-1][1]
        for _,t in parts[:-1]:
            if re.search(r'%[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z%]',t):
                problems.append(f"{f.name}:{src.count(chr(10),0,parts[0][0])+1} CONCAT-SPEC literal: {t!r}")
        line=src.count('\n',0,parts[0][0])+1
        checked+=1
        errs,consuming=validate(fmt)
        # count args: top-level commas in .format(...)
        depth=0; args=0; instr=False; esc=False; k=m.end(); has=False
        while k<len(src):
            ch=src[k]
            if instr:
                if esc: esc=False
                elif ch=='\\': esc=True
                elif ch=='"': instr=False
            elif ch=='"': instr=True
            elif ch in '([{': depth+=1
            elif ch in ')]}':
                if depth==0: break
                depth-=1
            elif ch==',' and depth==0: args+=1
            if not ch.isspace(): has=True
            k+=1
        nargs=args+1 if has else 0
        if '${' in fmt or re.search(r'\$[A-Za-z_]',fmt):
            # template inside format string: only flag non-numeric-looking
            for t in re.findall(r'\$\{([^}]*)\}|\$([A-Za-z_]\w*)',fmt):
                expr=t[0] or t[1]
                if expr not in ('decimals',):
                    problems.append(f"{f.name}:{line} TEMPLATE in format string: ${{{expr}}} :: {fmt!r}")
        for e in errs:
            problems.append(f"{f.name}:{line} {e}")
        if consuming!=nargs:
            problems.append(f"{f.name}:{line} arg count specs={consuming} args={nargs} :: {fmt!r}")
print(f"checked {checked} format receivers in {len(files)} files")
for p in problems: print("PROBLEM:",p)
print(f"{len(problems)} problems")
sys.exit(1 if problems else 0)
