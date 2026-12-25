import sys
def sub(f,*prs):
    s=open(f).read()
    for a,b in prs:
        assert a in s,(f,a[:80]); s=s.replace(a,b)
    open(f,'w').write(s)
