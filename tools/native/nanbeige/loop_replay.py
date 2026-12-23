"""Offline causal replay of the Java lookup and neural proposals."""
DIGITS = [152368,152367,152375,152385,152395,152394,152408,152413,152411,152398]


def lookup(prefix):
    for width in range(3, min(32, len(prefix)//2)+1):
        old, new = prefix[-2*width:-width], prefix[-width:]
        changes = [(i,a,b) for i,(a,b) in enumerate(zip(old,new)) if a != b]
        if not changes:
            return new[:3]
        if len(changes) == 1:
            i,a,b = changes[0]
            if a in DIGITS and b in DIGITS:
                digit = 2*DIGITS.index(b)-DIGITS.index(a)
                if 0 <= digit < 10:
                    new[i] = DIGITS[digit]
                    return new[:3]
    for length in range(min(len(prefix)-1,16),1,-1):
        for end in range(len(prefix)-1,length-1,-1):
            if prefix[end-length:end] == prefix[-length:]:
                return prefix[end:end+3]
    return []


def replay(ids, prompt, propose, limit=None):
    if not 1 <= prompt < len(ids) <= 128:
        raise ValueError("invalid trace length")
    end = len(ids) if limit is None else prompt+limit
    if end < len(ids) or (end > len(ids) and ids[-1] != 166101):
        raise ValueError("incomplete replay")
    size = prompt+1
    rounds = verified = accepted = drafted = 0
    while size < len(ids):
        candidates = propose(ids[:size]) if size <= 125 else []
        if len(candidates) > 3:
            raise ValueError("too many candidates")
        rounds += 1
        verified += int(bool(candidates) and size+1 < end)
        drafted += len(candidates) if size+1 < end else 0
        for token in candidates:
            if size+1 >= len(ids) or token != ids[size] or token == 166101:
                break
            accepted += 1
            size += 1
        size += 1
    return dict(rounds=rounds, verified=verified, accepted=accepted, drafted=drafted)
