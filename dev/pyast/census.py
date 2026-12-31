import ast, sys, json, collections, os, pathlib
def vocab():
    seen={}
    def walk(c):
        for s in c.__subclasses__():
            if s.__module__ in ('ast','_ast'):
                seen[s.__name__]={'fields':list(getattr(s,'_fields',())),
                                  'attrs':list(getattr(s,'_attributes',())),
                                  'base':s.__bases__[0].__name__}
                walk(s)
    walk(ast.AST)
    return seen
v=vocab()
print("PYTHON", sys.version.split()[0])
print("AST node classes:", len(v))
bybase=collections.Counter(x['base'] for x in v.values())
print("by base:", dict(bybase.most_common()))
abstract=[k for k,x in v.items() if x['base']=='AST']
print("abstract sums:", abstract)
print("positioned (have lineno):", sum(1 for x in v.values() if 'lineno' in x['attrs']))
# corpus census
roots=sys.argv[1:]
files=[]
for r in roots:
    for p in pathlib.Path(r).rglob('*.py'):
        if '/.git/' in str(p): continue
        files.append(p)
kinds=collections.Counter(); decls=0; bad=[]; toplevel=collections.Counter()
srcbytes=0
for p in files:
    try:
        src=p.read_text(encoding='utf-8'); srcbytes+=len(src)
        t=ast.parse(src)
    except Exception as e:
        bad.append((str(p), type(e).__name__)); continue
    for n in ast.walk(t):
        kinds[type(n).__name__]+=1
    for n in t.body:
        toplevel[type(n).__name__]+=1
        if isinstance(n,(ast.FunctionDef,ast.AsyncFunctionDef,ast.ClassDef)): decls+=1
    for n in ast.walk(t):
        if isinstance(n,ast.ClassDef):
            for m in n.body:
                if isinstance(m,(ast.FunctionDef,ast.AsyncFunctionDef)): decls+=1
print("CORPUS files:", len(files), "unparsed:", len(bad), "bytes:", srcbytes)
print("top-level decls+methods:", decls)
print("distinct kinds used:", len(kinds))
print("unused-by-corpus:", len(set(v)-set(kinds)))
print("top20 kinds:", kinds.most_common(20))
print("toplevel stmt kinds:", dict(toplevel.most_common()))
if bad: print("BAD:", bad[:5])
