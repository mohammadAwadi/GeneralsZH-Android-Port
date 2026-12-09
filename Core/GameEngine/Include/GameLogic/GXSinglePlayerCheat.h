/*
**	Command & Conquer Generals Zero Hour(tm)
**	Copyright 2025 Electronic Arts Inc.
**
**	This program is free software: you can redistribute it and/or modify
**	it under the terms of the GNU General Public License as published by
**	the Free Software Foundation, either version 3 of the License, or
**	(at your option) any later version.
**
**	This program is distributed in the hope that it will be useful,
**	but WITHOUT ANY WARRANTY; without even the implied warranty of
**	MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
**	GNU General Public License for more details.
**
**	You should have received a copy of the GNU General Public License
**	along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/

// GeneralsX @feature Android port 13/11/2026 Cheats for games against the computer only (campaign,
// skirmish, Generals' Challenge), asked for by a player. The menu (CheatMenu.cpp) sends
// MSG_GX_SINGLE_PLAYER_CHEAT, and the game logic applies it (GameLogicDispatch.cpp): so the cheat is
// part of the game's record and a replay of the game repeats it. The logic refuses it whenever the
// game has more than one human player, live or in a replay, so a network game can never take one.
#pragma once

#include <cstring>

#include "Common/NameKeyGenerator.h"
#include "Common/Player.h"
#include "Common/PlayerList.h"
#include "GameLogic/GameLogic.h"

namespace GXSinglePlayerCheat
{
enum Cheat
{
	ADD_CASH = 0,          ///< +10000 money
	TOGGLE_INSTANT_BUILD,  ///< every unit, building and upgrade done at once (Player::buildsInstantly)
	REVEAL_MAP,            ///< the whole map revealed
	ADD_GENERAL_POINT,     ///< one General's point (science purchase point)
	// GeneralsX @feature Android port 09/12/2026 Sent by the floating cheat button (AndroidCheatOverlay).
	INSTANT_BUILD_ALL,     ///< instant build for every side, computer players included (on, or off if all have it)
	SET_DIPLOMACY,         ///< arguments 1 and 2: two player indexes, argument 3: ENEMIES or ALLIES; set both ways
	SET_LAST_MAN_STANDING, ///< argument 1: 1 on, 0 off; victory only for the last side standing, allies included
	COUNT
};

/// True when every playable side still in the game already builds instantly: then INSTANT_BUILD_ALL
/// turns it off for all, else on for all. One definition for the logic and the on-screen message.
inline Bool allSidesBuildInstantly()
{
	if (ThePlayerList == nullptr)
		return FALSE;
	Int sides = 0;
	for (Int i = 0; i < ThePlayerList->getPlayerCount(); ++i)
	{
		const Player *player = ThePlayerList->getNthPlayer(i);
		if (player == nullptr || player == ThePlayerList->getNeutralPlayer() || !player->isPlayableSide()
			|| !player->isPlayerActive())
			continue;
		++sides;
		if (!player->buildsInstantly())
			return FALSE;
	}
	return sides > 0;
}

/// GeneralsX @feature Android port 09/12/2026 Diplomacy state of the current match, kept by the logic
/// (same on every replay): the "last side standing" rule (VictoryConditions) and betrayals -- a human
/// who destroys BETRAYAL_KILLS objects of an ally makes that ally an enemy for good (Object::scoreTheKill),
/// and SET_DIPLOMACY then refuses to make the pair allies again. Cleared with every new match
/// (VictoryConditions::reset). Not kept in save games.
enum { BETRAYAL_KILLS = 3 };

struct DiplomacyState
{
	Bool lastManStanding;
	UnsignedByte allyKills[MAX_PLAYER_COUNT][MAX_PLAYER_COUNT];	///< [killer][victim]
	Bool betrayed[MAX_PLAYER_COUNT][MAX_PLAYER_COUNT];
};

inline DiplomacyState &diplomacyState()
{
	static DiplomacyState s_state;	// zero-initialized
	return s_state;
}

inline void resetDiplomacyState()
{
	memset(&diplomacyState(), 0, sizeof(DiplomacyState));
}

inline Bool isBetrayed(Int a, Int b)
{
	if (a < 0 || b < 0 || a >= MAX_PLAYER_COUNT || b >= MAX_PLAYER_COUNT)
		return FALSE;
	return diplomacyState().betrayed[a][b] || diplomacyState().betrayed[b][a];
}

/// The sides the diplomacy menu lists and can change: playable, still in the game, not an observer.
inline Bool isDiplomacySide(const Player *player)
{
	return player != nullptr && ThePlayerList != nullptr && player != ThePlayerList->getNeutralPlayer()
		&& player->isPlayableSide() && player->isPlayerActive();
}

/// Human players who play. Every skirmish and network game also has the "ReplayObserver" player,
/// flagged human (GameLogic::startNewGame), and a network game may have human observers: neither
/// counts (owner's skirmish, 14/11: counted, it hid the menu).
inline Int humanPlayers()
{
	static const NameKeyType observerKey = NAMEKEY("ReplayObserver");
	Int humans = 0;
	if (ThePlayerList)
		for (Int i = 0; i < ThePlayerList->getPlayerCount(); ++i)
		{
			const Player *player = ThePlayerList->getNthPlayer(i);
			if (player && player->getPlayerType() == PLAYER_HUMAN && !player->isPlayerObserver()
				&& player->getPlayerNameKey() != observerKey)
				++humans;
		}
	return humans;
}

/// The logic's test, the same live and in a replay of the game.
inline Bool allowedInLogic()
{
	return TheGameLogic && !TheGameLogic->isInMultiplayerGame() && humanPlayers() <= 1;
}

/// The menu's test: a game being played (not watched) against the computer.
inline Bool menuAvailable()
{
	return TheGameLogic && TheGameLogic->isInGame() && !TheGameLogic->isInShellGame()
		&& !TheGameLogic->isInReplayGame() && allowedInLogic();
}
}
