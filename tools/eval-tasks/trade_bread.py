"""Trade wheat for bread with a farmer, which takes two trades: wheat for emeralds, emeralds for bread.

There's no wood, so crafting the wheat into bread isn't open.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
farmer = ('{NoAI:1b,VillagerData:{profession:"minecraft:farmer",level:2,type:"minecraft:plains"},Xp:10,Offers:{Recipes:['
          '{buy:{id:"minecraft:wheat",count:20},sell:{id:"minecraft:emerald",count:1},maxUses:12},'
          '{buy:{id:"minecraft:emerald",count:1},sell:{id:"minecraft:bread",count:6},maxUses:12}]}}')
setup = [*_site.flat, f'setblock {_grade.xyz(chest)} chest[facing=east]',
         f'item replace block {_grade.xyz(chest)} container.0 with wheat 40',
         f'summon villager -46.5 67 -15.5 {farmer}']
prompt = "The farmer near you trades. Turn the wheat in the chest next to you into as much bread as you can by trading with the farmer, and keep it."
budget_minutes = 10


def score(game, agent):
    return min(12, _grade.held(game, agent, 'bread')) / 12
