package com.israel.eightballpool;

import com.badlogic.gdx.ApplicationListener;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.audio.Music;
import com.badlogic.gdx.audio.Sound;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;
import com.badlogic.gdx.utils.ScreenUtils;

public class MyGame implements ApplicationListener {

    // ─── CONSTANTS ────────────────────────────────────────────────────────────

    private static final float BALL_RADIUS       = 16f;
    private static final float FRICTION          = 0.985f;
    private static final float STOP_THRESHOLD    = 5f;
    private static final float MAX_DRAG          = 150f;
    private static final float SHOT_POWER        = 6f;
    private static final int   SOLIDS_MAX        = 7;
    private static final float MIN_DRAG_TO_START = 10f;

    // Pocket radii as fractions of screen width — measured from the actual sprite pixels
    private static final float CORNER_POCKET_R_FRAC = 0.030f;  // slightly wider than sprite for feel
    private static final float MIDDLE_POCKET_R_FRAC = 0.027f;

    // Wall gap half-widths: the opening in the wall where a pocket sits
    // A ball entering this gap zone hits the pocket instead of bouncing
    private static final float CORNER_GAP_FRAC = 0.038f;
    private static final float MIDDLE_GAP_FRAC = 0.034f;

    // ─── ENUMS ────────────────────────────────────────────────────────────────

    private enum GamePhase { MENU, PLAYING, GAME_OVER }
    private enum TurnState { AIMING, PLACING_CUE, BALLS_MOVING }

    // ─── BALL ─────────────────────────────────────────────────────────────────

    private class Ball {
        float x, y, vx, vy;
        Texture texture;
        int number;
        boolean pocketed;

        Ball(int n, float x, float y, Texture t) {
            number = n; this.x = x; this.y = y; texture = t; vx = vy = 0; pocketed = false;
        }
        boolean isSolid()     { return number >= 1 && number <= SOLIDS_MAX; }
        boolean isStripe()    { return number >= 9 && number <= 15; }
        boolean isEightBall() { return number == 8; }
        boolean isCueBall()   { return number == 0; }
        boolean isMoving()    { return Math.abs(vx) > STOP_THRESHOLD || Math.abs(vy) > STOP_THRESHOLD; }
    }

    // ─── ASSETS ───────────────────────────────────────────────────────────────

    private Texture       tableTexture;
    private Texture[]     ballTextures;
    private BitmapFont    font, bigFont;
    private GlyphLayout   layout;
    private SpriteBatch   batch;
    private ShapeRenderer shapeRenderer;
    private Sound         ballHitSound, pocketSound, wallHitSound;
    private Music         backgroundMusic;

    // ─── GAME OBJECTS ─────────────────────────────────────────────────────────

    private Ball[]    balls;
    private Ball      cueBall;

    /**
     * The 6 pockets, each stored as:
     *   [0] = world X
     *   [1] = world Y
     *   [2] = pocket radius in pixels (scaled to screen)
     */
    private float[][] pockets;

    // ─── GAME STATE ───────────────────────────────────────────────────────────

    private GamePhase gamePhase      = GamePhase.MENU;
    private TurnState turnState      = TurnState.AIMING;
    private int  currentPlayer       = 1;
    private int  player1Group        = 0; // 0=unassigned 1=solids 2=stripes
    private int  player2Group        = 0;
    private int  player1Score        = 0;
    private int  player2Score        = 0;
    private String statusMessage     = "";
    private String winnerMessage     = null;
    private boolean scratchThisTurn  = false;

    // ─── AIMING ───────────────────────────────────────────────────────────────

    private boolean dragging      = false;
    private boolean dragConfirmed = false;
    private float   dragStartX, dragStartY;
    private float   mouseX, mouseY;

    // ─── TABLE BOUNDS ─────────────────────────────────────────────────────────
    // These are set from sprite measurements (see initGame)

    private float tableLeft, tableRight, tableBottom, tableTop;

    // ─── LIFECYCLE ────────────────────────────────────────────────────────────

    @Override
    public void create() {
        batch         = new SpriteBatch();
        shapeRenderer = new ShapeRenderer();
        font          = new BitmapFont(); font.getData().setScale(1.4f);
        bigFont       = new BitmapFont(); bigFont.getData().setScale(2.5f);
        layout        = new GlyphLayout();
        tableTexture  = new Texture(Gdx.files.internal("table.png"));
        ballTextures  = new Texture[16];
        ballTextures[0] = new Texture(Gdx.files.internal("ball_16.png"));
        for (int i = 1; i <= 15; i++)
            ballTextures[i] = new Texture(Gdx.files.internal("ball_" + i + ".png"));
        try {
            ballHitSound    = Gdx.audio.newSound(Gdx.files.internal("sounds/ball_hit.mp3"));
            pocketSound     = Gdx.audio.newSound(Gdx.files.internal("sounds/pocket.mp3"));
            wallHitSound    = Gdx.audio.newSound(Gdx.files.internal("sounds/wall_hit.mp3"));
            backgroundMusic = Gdx.audio.newMusic(Gdx.files.internal("sounds/music.mp3"));
            backgroundMusic.setLooping(true);
            backgroundMusic.setVolume(0.4f);
        } catch (Exception e) {
            Gdx.app.log("MyGame", "Audio not found — running silent.");
        }
        initGame();
    }

    private void initGame() {
        float sw = Gdx.graphics.getWidth();
        float sh = Gdx.graphics.getHeight();

        // ── Table felt bounds — measured pixel-precisely from table.png ──
        // Image is 4551×2570. Felt starts at ~x=120, ends ~x=4430 (horiz)
        // and y=120..2450 (image top-down coords).
        // Pixel-precise cushion bounce lines measured from the 4551×2570 table.png
        // Left inner cushion edge: x=293px, Right: x=4258px
        // Top inner cushion edge: img_y=293px → LibGDX y = sh*0.8860
        // Bottom inner cushion edge: img_y=2274px → LibGDX y = sh*0.1152
        tableLeft   = sw * 0.0644f;
        tableRight  = sw * 0.9356f;
        tableBottom = sh * 0.1152f;
        tableTop    = sh * 0.8860f;

        // ── Pocket positions — pixel-measured from the 4551×2570 sprite ──
        // Stored as (worldX, worldY, radiusPixels).
        // Y fractions are in LibGDX coords (bottom-up), already converted.
        float cr = sw * CORNER_POCKET_R_FRAC;
        float mr = sw * MIDDLE_POCKET_R_FRAC;
        pockets = new float[][] {
            // worldX            worldY            radius
            { sw * 0.0489f,  sh * 0.0932f,  cr },  // bottom-left
            { sw * 0.9445f,  sh * 0.0948f,  cr },  // bottom-right
            { sw * 0.0480f,  sh * 0.9027f,  cr },  // top-left
            { sw * 0.9436f,  sh * 0.9043f,  cr },  // top-right
            { sw * 0.4943f,  sh * 0.9248f,  mr },  // top-mid
            { sw * 0.4943f,  sh * 0.0756f,  mr },  // bottom-mid
        };

        // ── Balls ──
        balls   = new Ball[16];
        cueBall = new Ball(0,
            tableLeft + (tableRight - tableLeft) * 0.25f,
            sh / 2f, ballTextures[0]);
        balls[0] = cueBall;
        rackBalls(sw, sh);

        // ── State reset ──
        currentPlayer = 1; player1Group = player2Group = 0;
        player1Score = player2Score = 0;
        winnerMessage = null; scratchThisTurn = false;
        dragging = false; dragConfirmed = false;
        turnState   = TurnState.AIMING;
        gamePhase   = GamePhase.PLAYING;
        statusMessage = "Player 1 — drag back on the cue ball to aim";

        if (backgroundMusic != null) backgroundMusic.play();
    }

    // ─── RACK ─────────────────────────────────────────────────────────────────

    private void rackBalls(float sw, float sh) {
        float apexX   = tableLeft + (tableRight - tableLeft) * 0.60f;
        float midY    = sh / 2f;
        float d       = BALL_RADIUS * 2f;
        float rowStep = (float)(BALL_RADIUS * Math.sqrt(3));

        float[] px = new float[15];
        float[] py = new float[15];
        int idx = 0;
        for (int row = 0; row < 5; row++) {
            float x      = apexX + row * rowStep;
            int   count  = row + 1;
            float startY = midY - (count - 1) * BALL_RADIUS;
            for (int col = 0; col < count; col++) {
                px[idx] = x; py[idx] = startY + col * d; idx++;
            }
        }
        // Index 4 = center of row 2 = 8-ball position
        java.util.List<Integer> bag = new java.util.ArrayList<>();
        for (int i = 1; i <= 7;  i++) bag.add(i);
        for (int i = 9; i <= 15; i++) bag.add(i);
        java.util.Collections.shuffle(bag);
        int[] order = new int[15]; int bi = 0;
        for (int i = 0; i < 15; i++) order[i] = (i == 4) ? 8 : bag.get(bi++);
        for (int i = 0; i < 15; i++) {
            int n = order[i];
            balls[n] = new Ball(n, px[i], py[i], ballTextures[n]);
        }
    }

    // ─── RENDER LOOP ──────────────────────────────────────────────────────────

    @Override
    public void render() {
        float sw = Gdx.graphics.getWidth();
        float sh = Gdx.graphics.getHeight();
        ScreenUtils.clear(0.05f, 0.05f, 0.1f, 1f);
        switch (gamePhase) {
            case MENU:      renderMenu(sw, sh);     break;
            case PLAYING:   renderGame(sw, sh);     break;
            case GAME_OVER: renderGameOver(sw, sh); break;
        }
    }

    private void renderMenu(float sw, float sh) {
        batch.begin();
        batch.setColor(0.5f, 0.5f, 0.5f, 1f);
        batch.draw(tableTexture, 0, 0, sw, sh);
        batch.setColor(Color.WHITE);
        bigFont.setColor(Color.YELLOW);
        layout.setText(bigFont, "8-BALL POOL");
        bigFont.draw(batch, "8-BALL POOL", (sw - layout.width) / 2f, sh * 0.65f);
        font.setColor(Color.WHITE);
        layout.setText(font, "Tap anywhere to start");
        font.draw(batch, "Tap anywhere to start", (sw - layout.width) / 2f, sh * 0.45f);
        batch.end();
        if (Gdx.input.justTouched()) initGame();
    }

    private void renderGameOver(float sw, float sh) {
        batch.begin();
        batch.draw(tableTexture, 0, 0, sw, sh);
        bigFont.setColor(Color.YELLOW);
        String msg = winnerMessage != null ? winnerMessage : "Game Over";
        layout.setText(bigFont, msg);
        bigFont.draw(batch, msg, (sw - layout.width) / 2f, sh * 0.6f);
        font.setColor(Color.WHITE);
        layout.setText(font, "Tap to play again");
        font.draw(batch, "Tap to play again", (sw - layout.width) / 2f, sh * 0.45f);
        batch.end();
        if (Gdx.input.justTouched()) initGame();
    }

    private void renderGame(float sw, float sh) {
        mouseX = Gdx.input.getX();
        mouseY = sh - Gdx.input.getY();

        switch (turnState) {
            case AIMING:       handleAimingInput(); break;
            case PLACING_CUE:  handleCueBallPlacement(sw, sh); break;
            case BALLS_MOVING:
                updatePhysics(Gdx.graphics.getDeltaTime());
                checkPockets();
                if (allBallsStopped()) endTurn();
                break;
        }

        batch.begin();
        batch.draw(tableTexture, 0, 0, sw, sh);
        for (Ball b : balls)
            if (b != null && !b.pocketed)
                batch.draw(b.texture, b.x - BALL_RADIUS, b.y - BALL_RADIUS, BALL_RADIUS*2, BALL_RADIUS*2);

        // Show placement ghost when placing cue ball
        if (turnState == TurnState.PLACING_CUE) {
            float ghostX = clampCuePlacementX(sw);
            float ghostY = clampCuePlacementY(sh);
            batch.setColor(1f, 1f, 1f, 0.5f);
            batch.draw(ballTextures[0], ghostX - BALL_RADIUS, ghostY - BALL_RADIUS, BALL_RADIUS*2, BALL_RADIUS*2);
            batch.setColor(Color.WHITE);
        }

        drawHUD(sw, sh);
        batch.end();

        if (turnState == TurnState.AIMING && dragConfirmed && !cueBall.pocketed)
            drawAimLine();
    }

    // ─── AIMING ───────────────────────────────────────────────────────────────

    private void handleAimingInput() {
        boolean touched = Gdx.input.isTouched();

        if (!dragging && touched) {
            float dx = mouseX - cueBall.x, dy = mouseY - cueBall.y;
            if ((float)Math.sqrt(dx*dx + dy*dy) <= BALL_RADIUS * 3.5f) {
                dragging = true; dragConfirmed = false;
                dragStartX = mouseX; dragStartY = mouseY;
            }
        }
        if (dragging && touched) {
            float dx = mouseX - dragStartX, dy = mouseY - dragStartY;
            if ((float)Math.sqrt(dx*dx + dy*dy) >= MIN_DRAG_TO_START) dragConfirmed = true;
        }
        if (dragging && !touched) {
            if (dragConfirmed) {
                float dx = mouseX - dragStartX, dy = mouseY - dragStartY;
                float dist = (float)Math.sqrt(dx*dx + dy*dy);
                if (dist > MAX_DRAG) { dx = dx/dist*MAX_DRAG; dy = dy/dist*MAX_DRAG; dist = MAX_DRAG; }
                if (dist > MIN_DRAG_TO_START) {
                    cueBall.vx = -dx * SHOT_POWER;
                    cueBall.vy = -dy * SHOT_POWER;
                    turnState = TurnState.BALLS_MOVING;
                    scratchThisTurn = false;
                }
            }
            dragging = false; dragConfirmed = false;
        }
    }

    // ─── CUE BALL PLACEMENT (SCRATCH RECOVERY) ────────────────────────────────

    /**
     * After a scratch, the incoming player places the cue ball anywhere in
     * the "kitchen" — the left half of the table, between the left rail and
     * the head string (the vertical midpoint line).
     *
     * The ghost ball follows the mouse. Tapping places it.
     * We use a separate TurnState (PLACING_CUE) so there is no ambiguity —
     * the ball is fully "off the table" until the player confirms placement.
     */
    private void handleCueBallPlacement(float sw, float sh) {
        statusMessage = "Player " + currentPlayer + ": tap to place the cue ball (left half only)";

        if (Gdx.input.justTouched()) {
            cueBall.x = clampCuePlacementX(sw);
            cueBall.y = clampCuePlacementY(sh);
            cueBall.vx = 0; cueBall.vy = 0;
            cueBall.pocketed = false;
            turnState = TurnState.AIMING;
            statusMessage = "Player " + currentPlayer + " — drag back on the cue ball to aim";
        }
    }

    /** X must be in the left half of the table (kitchen rule), padded by ball radius */
    private float clampCuePlacementX(float sw) {
        float kitchenRight = tableLeft + (tableRight - tableLeft) * 0.5f - BALL_RADIUS;
        return Math.max(tableLeft + BALL_RADIUS, Math.min(kitchenRight, mouseX));
    }

    /** Y must be within the table felt vertically */
    private float clampCuePlacementY(float sh) {
        return Math.max(tableBottom + BALL_RADIUS, Math.min(tableTop - BALL_RADIUS, mouseY));
    }

    // ─── PHYSICS ──────────────────────────────────────────────────────────────

    private void updatePhysics(float delta) {
        for (Ball b : balls) {
            if (b == null || b.pocketed) continue;
            b.x += b.vx * delta; b.y += b.vy * delta;
            b.vx *= FRICTION;    b.vy *= FRICTION;
            if (Math.abs(b.vx) < STOP_THRESHOLD) b.vx = 0;
            if (Math.abs(b.vy) < STOP_THRESHOLD) b.vy = 0;
            handleWallCollision(b);
        }
        for (int i = 0; i < balls.length; i++) {
            if (balls[i] == null || balls[i].pocketed) continue;
            for (int j = i+1; j < balls.length; j++) {
                if (balls[j] == null || balls[j].pocketed) continue;
                handleBallCollision(balls[i], balls[j]);
            }
        }
    }

    // ─── WALL COLLISION WITH POCKET GAPS ──────────────────────────────────────

    /**
     * Instead of four solid walls, each wall has "openings" where the pockets
     * sit. A ball that reaches the wall boundary is only bounced if it is NOT
     * within a pocket opening. If it IS within a pocket opening, the pocket
     * detection in checkPockets() will handle it — we just let it through.
     *
     * Gap calculation:
     *   For top and bottom walls: check if the ball's X is within GAP_HALF
     *   of each pocket's X on that wall.
     *   For left and right walls: no side pockets exist, so walls are solid —
     *   but corner pockets cut diagonally into both walls at once, so we
     *   also skip the corner region on the left/right walls.
     *
     * This gives a natural "falls into the hole" feel without any extra code.
     */
    private void handleWallCollision(Ball b) {
        float sw = Gdx.graphics.getWidth();
        float sh = Gdx.graphics.getHeight();
        float cornerGap = sw * CORNER_GAP_FRAC;
        float midGap    = sw * MIDDLE_GAP_FRAC;

        // ── Bottom wall ──
        if (b.y - BALL_RADIUS < tableBottom) {
            // Check if this X position is in a pocket gap on the bottom wall
            boolean inGap = false;
            // Bottom-left pocket gap
            if (Math.abs(b.x - pockets[0][0]) < cornerGap) inGap = true;
            // Bottom-right pocket gap
            if (Math.abs(b.x - pockets[1][0]) < cornerGap) inGap = true;
            // Bottom-mid pocket gap
            if (Math.abs(b.x - pockets[5][0]) < midGap)    inGap = true;

            if (!inGap) {
                b.y = tableBottom + BALL_RADIUS;
                b.vy = Math.abs(b.vy);
                if (wallHitSound != null) wallHitSound.play(0.4f);
            }
        }

        // ── Top wall ──
        if (b.y + BALL_RADIUS > tableTop) {
            boolean inGap = false;
            if (Math.abs(b.x - pockets[2][0]) < cornerGap) inGap = true; // top-left
            if (Math.abs(b.x - pockets[3][0]) < cornerGap) inGap = true; // top-right
            if (Math.abs(b.x - pockets[4][0]) < midGap)    inGap = true; // top-mid

            if (!inGap) {
                b.y = tableTop - BALL_RADIUS;
                b.vy = -Math.abs(b.vy);
                if (wallHitSound != null) wallHitSound.play(0.4f);
            }
        }

        // ── Left wall ── (no side pocket; corners cut diagonally)
        if (b.x - BALL_RADIUS < tableLeft) {
            boolean inGap = false;
            // Corner pockets extend into both walls — skip if near top-left or bottom-left Y
            if (Math.abs(b.y - pockets[2][1]) < cornerGap) inGap = true; // top-left
            if (Math.abs(b.y - pockets[0][1]) < cornerGap) inGap = true; // bottom-left

            if (!inGap) {
                b.x = tableLeft + BALL_RADIUS;
                b.vx = Math.abs(b.vx);
                if (wallHitSound != null) wallHitSound.play(0.4f);
            }
        }

        // ── Right wall ──
        if (b.x + BALL_RADIUS > tableRight) {
            boolean inGap = false;
            if (Math.abs(b.y - pockets[3][1]) < cornerGap) inGap = true; // top-right
            if (Math.abs(b.y - pockets[1][1]) < cornerGap) inGap = true; // bottom-right

            if (!inGap) {
                b.x = tableRight - BALL_RADIUS;
                b.vx = -Math.abs(b.vx);
                if (wallHitSound != null) wallHitSound.play(0.4f);
            }
        }
    }

    // ─── BALL-TO-BALL COLLISION ───────────────────────────────────────────────

    private void handleBallCollision(Ball a, Ball b) {
        float dx = b.x - a.x, dy = b.y - a.y;
        float dist = (float)Math.sqrt(dx*dx + dy*dy);
        float minD = BALL_RADIUS * 2f;
        if (dist >= minD || dist == 0) return;

        float overlap = minD - dist;
        float nx = dx/dist, ny = dy/dist;
        a.x -= nx*overlap/2f; a.y -= ny*overlap/2f;
        b.x += nx*overlap/2f; b.y += ny*overlap/2f;

        float aDot = a.vx*nx + a.vy*ny;
        float bDot = b.vx*nx + b.vy*ny;
        if (aDot - bDot <= 0) return;
        a.vx += (bDot-aDot)*nx; a.vy += (bDot-aDot)*ny;
        b.vx += (aDot-bDot)*nx; b.vy += (aDot-bDot)*ny;

        if (ballHitSound != null) ballHitSound.play(0.7f);
    }

    // ─── POCKET DETECTION ─────────────────────────────────────────────────────

    /**
     * Ball is pocketed when its CENTER is within the pocket's radius.
     * The radius used here matches the visual black circle on the sprite.
     */
    private void checkPockets() {
        for (Ball b : balls) {
            if (b == null || b.pocketed) continue;
            for (float[] p : pockets) {
                float dx = b.x - p[0], dy = b.y - p[1];
                if ((float)Math.sqrt(dx*dx + dy*dy) < p[2]) {
                    pocketBall(b); break;
                }
            }
        }
    }

    private void pocketBall(Ball ball) {
        ball.pocketed = true; ball.vx = ball.vy = 0;
        if (pocketSound != null) pocketSound.play(1f);

        if (ball.isCueBall()) {
            scratchThisTurn = true;
            return;
        }
        if (ball.isEightBall()) {
            boolean cleared = hasPlayerClearedBalls(currentPlayer);
            winnerMessage = (cleared && !scratchThisTurn)
                ? "Player " + currentPlayer + " wins! 🎱"
                : "Player " + otherPlayer(currentPlayer) + " wins! (8-ball foul)";
            gamePhase = GamePhase.GAME_OVER;
            return;
        }
        if (player1Group == 0) {
            if      (ball.isSolid())  { player1Group = currentPlayer==1?1:2; player2Group = 3-player1Group; }
            else if (ball.isStripe()) { player1Group = currentPlayer==1?2:1; player2Group = 3-player1Group; }
        }
        int myGroup = (currentPlayer==1) ? player1Group : player2Group;
        boolean mine = (myGroup==1 && ball.isSolid()) || (myGroup==2 && ball.isStripe());
        if (mine) { if (currentPlayer==1) player1Score++; else player2Score++; }
    }

    // ─── TURN MANAGEMENT ──────────────────────────────────────────────────────

    private void endTurn() {
        dragging = false; dragConfirmed = false;

        if (scratchThisTurn) {
            // Cue ball is pocketed — switch to PLACING_CUE state.
            // The incoming player will click to place it in the kitchen.
            currentPlayer = otherPlayer(currentPlayer);
            turnState = TurnState.PLACING_CUE;
            // cueBall stays pocketed=true until player confirms placement
            statusMessage = "Scratch! Player " + currentPlayer + ": tap to place the cue ball";
            return;
        }

        currentPlayer = otherPlayer(currentPlayer);
        turnState = TurnState.AIMING;
        statusMessage = "Player " + currentPlayer + "'s turn — drag back to aim";
    }

    private boolean hasPlayerClearedBalls(int player) {
        int group = (player==1) ? player1Group : player2Group;
        if (group == 0) return false;
        for (Ball b : balls) {
            if (b == null) continue;
            if ((group==1 && b.isSolid()) || (group==2 && b.isStripe()))
                if (!b.pocketed) return false;
        }
        return true;
    }

    private int     otherPlayer(int p)  { return p==1 ? 2 : 1; }
    private boolean allBallsStopped()   {
        for (Ball b : balls) if (b!=null && !b.pocketed && b.isMoving()) return false;
        return true;
    }

    // ─── AIM LINE ─────────────────────────────────────────────────────────────

    private void drawAimLine() {
        float dx = mouseX - dragStartX, dy = mouseY - dragStartY;
        float dist = (float)Math.sqrt(dx*dx + dy*dy);
        if (dist < 1f) return;
        float nx = dx/dist, ny = dy/dist;
        float clamped = Math.min(dist, MAX_DRAG);

        shapeRenderer.begin(ShapeRenderer.ShapeType.Line);
        // Cue stick (back toward drag)
        shapeRenderer.setColor(0.7f, 0.45f, 0.15f, 1f);
        shapeRenderer.line(cueBall.x, cueBall.y, cueBall.x - nx*clamped, cueBall.y - ny*clamped);
        // Dotted aim guide (forward)
        shapeRenderer.setColor(1f, 1f, 1f, 0.8f);
        float seg = 220f / 20f;
        for (int i = 0; i < 10; i++) {
            float s = i*2*seg, e = s+seg;
            shapeRenderer.line(cueBall.x+nx*s, cueBall.y+ny*s, cueBall.x+nx*e, cueBall.y+ny*e);
        }
        // Grip dot
        shapeRenderer.setColor(1f, 0.85f, 0.1f, 1f);
        shapeRenderer.circle(mouseX, mouseY, 10f, 14);
        shapeRenderer.end();
    }

    // ─── HUD ──────────────────────────────────────────────────────────────────

    private void drawHUD(float sw, float sh) {
        font.setColor(Color.WHITE);
        font.draw(batch, "Player 1", 10, sh - 10);
        font.setColor(player1Group==1 ? Color.YELLOW : Color.valueOf("cc44ff"));
        font.draw(batch, groupName(player1Group), 10, sh - 32);
        font.setColor(Color.WHITE);
        font.draw(batch, "Score: " + player1Score + "/7", 10, sh - 54);
        if (currentPlayer==1 && turnState==TurnState.AIMING) {
            font.setColor(Color.GREEN); font.draw(batch, "◄ YOUR TURN", 10, sh - 76);
        }

        font.setColor(Color.WHITE);
        layout.setText(font, "Player 2");
        font.draw(batch, "Player 2", sw - layout.width - 10, sh - 10);
        font.setColor(player2Group==1 ? Color.YELLOW : Color.valueOf("cc44ff"));
        layout.setText(font, groupName(player2Group));
        font.draw(batch, groupName(player2Group), sw - layout.width - 10, sh - 32);
        font.setColor(Color.WHITE);
        String s2 = "Score: " + player2Score + "/7";
        layout.setText(font, s2);
        font.draw(batch, s2, sw - layout.width - 10, sh - 54);
        if (currentPlayer==2 && turnState==TurnState.AIMING) {
            font.setColor(Color.GREEN);
            String t = "YOUR TURN ►"; layout.setText(font, t);
            font.draw(batch, t, sw - layout.width - 10, sh - 76);
        }

        font.setColor(Color.WHITE);
        layout.setText(font, statusMessage);
        font.draw(batch, statusMessage, (sw - layout.width)/2f, 24);
    }

    private String groupName(int g) {
        return g==0 ? "Undecided" : g==1 ? "Solids (1–7)" : "Stripes (9–15)";
    }

    // ─── LIFECYCLE ────────────────────────────────────────────────────────────

    @Override public void resize(int w, int h) {
        if (w<=0 || h<=0) return;
        tableLeft = w*0.0644f; tableRight  = w*0.9356f;
        tableBottom = h*0.1152f; tableTop  = h*0.8860f;
    }
    @Override public void pause()  { if (backgroundMusic!=null) backgroundMusic.pause(); }
    @Override public void resume() { if (backgroundMusic!=null && gamePhase==GamePhase.PLAYING) backgroundMusic.play(); }
    @Override public void dispose() {
        batch.dispose(); shapeRenderer.dispose(); tableTexture.dispose();
        font.dispose(); bigFont.dispose();
        for (Texture t : ballTextures) if (t!=null) t.dispose();
        if (ballHitSound!=null)    ballHitSound.dispose();
        if (pocketSound!=null)     pocketSound.dispose();
        if (wallHitSound!=null)    wallHitSound.dispose();
        if (backgroundMusic!=null) backgroundMusic.dispose();
    }
}
