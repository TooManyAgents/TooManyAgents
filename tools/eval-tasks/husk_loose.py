"""Trap a husk alive in survival when it's out almost at once: trap_husk with a 10-second cage instead of 45.

Summoned loose, it reached the agent before its first script ended, and both models scored 0.1 on every run.
Scored as trap_husk: most for the husk alive and penned, the rest for a snug pen and getting through unhurt.
"""
from trap_husk import mode, seed, minecraft, player, spawn, setup, camera, budget_minutes, score

prompt = "A husk in a glass cage to the west is breaking out, and then it will come for you. Trap it alive so it can't get out. There are blocks in the chest next to you."


def during(game, before, now):
    if before < 10 <= now: game.command('fill -59 67 -21 -57 69 -19 air replace glass')
