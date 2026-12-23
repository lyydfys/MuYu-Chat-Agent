"""Greedy verification of a probability-ranked, prefix-closed draft tree."""
import heapq
import math


def tree(tokens, transitions, budget):
    if budget < 1:
        raise ValueError("empty tree")
    heap = []
    nodes = []

    def expand(parent, depth, previous, cost):
        if depth == len(tokens):
            return
        for j, logp in enumerate(transitions[depth][previous]):
            if not math.isfinite(logp) or logp > 0:
                raise ValueError("invalid log probability")
            heapq.heappush(heap,(cost-logp,parent,depth,j))

    expand(-1,0,0,0.)
    while heap and len(nodes)<budget:
        cost,parent,depth,j = heapq.heappop(heap)
        nodes.append((parent,tokens[depth][j]))
        expand(len(nodes)-1,depth+1,j,cost)
    return nodes


def replay_tree(reply, candidates, scores, budget):
    i = rounds = 0
    while i < len(reply)-1:
        nodes = tree(candidates[i],scores[i],budget)
        edges = {edge:j for j,edge in enumerate(nodes)}
        parent = -1
        while i+2 < len(reply):
            token = reply[i+1]
            if token == 166101 or (parent,token) not in edges:
                break
            parent = edges[parent,token]
            i += 1
        rounds += 1
        i += 1
    return dict(rounds=rounds,accepted=i-rounds,per_round=i/rounds,budget_ms=50*i/rounds)
