package org.example;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;

public class Chip8 {
    // 4096 bytes of memory
    private final byte[] memory = new byte[4096];

    // 16 8-bit (1 byte) registers
    private final int[] V = new int[16];

    // The stack
    private final int[] stack = new int[16];
    private int sp;

    // 16 bit index register to point to memory addresses
    private int I;

    // 16-bit program counter  to track current instruction address
    private int pc;

    // Count down at 60hz when greater than 0
    private int delayTimer;
    private int soundTimer;

    // The screen. 64x32 (2048) pixels. true = black/on | false = white/off
    private final boolean[] framebuffer = new boolean[64 * 32];

    // The input keypad. 16 keys (0-F) true when pressed
    private final boolean[] keys = new boolean[16];

    private int waitingKey = -1;

    private final Random rand = new Random();

    private final byte[] fontSet = {
            (byte) 0xF0, (byte) 0x90, (byte) 0x90, (byte) 0x90, (byte) 0xF0, // 0
            (byte) 0x20, (byte) 0x60, (byte) 0x20, (byte) 0x20, (byte) 0x70, // 1
            (byte) 0xF0, (byte) 0x10, (byte) 0xF0, (byte) 0x80, (byte) 0xF0, // 2
            (byte) 0xF0, (byte) 0x10, (byte) 0xF0, (byte) 0x10, (byte) 0xF0, // 3
            (byte) 0x90, (byte) 0x90, (byte) 0xF0, (byte) 0x10, (byte) 0x10, // 4
            (byte) 0xF0, (byte) 0x80, (byte) 0xF0, (byte) 0x10, (byte) 0xF0, // 5
            (byte) 0xF0, (byte) 0x80, (byte) 0xF0, (byte) 0x90, (byte) 0xF0, // 6
            (byte) 0xF0, (byte) 0x10, (byte) 0x20, (byte) 0x40, (byte) 0x40, // 7
            (byte) 0xF0, (byte) 0x90, (byte) 0xF0, (byte) 0x90, (byte) 0xF0, // 8
            (byte) 0xF0, (byte) 0x90, (byte) 0xF0, (byte) 0x10, (byte) 0xF0, // 9
            (byte) 0xF0, (byte) 0x90, (byte) 0xF0, (byte) 0x90, (byte) 0x90, // A
            (byte) 0xE0, (byte) 0x90, (byte) 0xE0, (byte) 0x90, (byte) 0xE0, // B
            (byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0xF0, // C
            (byte) 0xE0, (byte) 0x90, (byte) 0x90, (byte) 0x90, (byte) 0xE0, // D
            (byte) 0xF0, (byte) 0x80, (byte) 0xF0, (byte) 0x80, (byte) 0xF0, // E
            (byte) 0xF0, (byte) 0x80, (byte) 0xF0, (byte) 0x80, (byte) 0x80  // F
    };

    public Chip8() {
        startAudioThread();
    }

    private void startAudioThread() {
        Thread audioThread = new Thread(() -> {
          try {
              float sampleRate = 44100f;
              AudioFormat format = new AudioFormat(sampleRate, 8, 1, true, false);
              SourceDataLine line = AudioSystem.getSourceDataLine(format);
              line.open(format, 2048);
              line.start();

              byte[] buffer = new byte[735];
              int phase = 0;
              int period = (int)(sampleRate / 440);

              while(!Thread.currentThread().isInterrupted()) {
                  if(soundTimer > 0) {
                      for(int i = 0; i < buffer.length; i++) {
                          buffer[i] = (byte)((phase < period / 2) ? 25 : -25);
                          phase = (phase + 1) % period;
                      }
                      line.write(buffer, 0, buffer.length);
                  } else {
                      line.flush();
                      Thread.sleep(5);
                  }
              }
          } catch (Exception e) {
              System.out.println("Audio initialization failed: " + e.getMessage());
          }
        });

        audioThread.setDaemon(true);
        audioThread.start();
    }


    public synchronized void initialize() {
        Arrays.fill(memory, (byte)0);
        Arrays.fill(V, 0);
        Arrays.fill(stack, 0);
        Arrays.fill(framebuffer, false);
        Arrays.fill(keys, false);
        this.sp = 0;
        this.I = 0;
        this.pc = 0x200; // Where the memory of rom data conventionally begins
        this.delayTimer = 0;
        this.soundTimer = 0;
        this.waitingKey = -1;
        System.arraycopy(fontSet, 0, memory, 0x050, fontSet.length); //Placing fontset in memory, indexed 0x050-0x09F
        //System.out.print(Arrays.toString(memory)); // Print memory
    }

    public synchronized boolean[] getScreen() {
        return framebuffer.clone();
    }

    public synchronized void loadRom(String filePath) throws IOException {
        byte[] romData = Files.readAllBytes(Paths.get(filePath));
        int maxRomSize = memory.length - 0x200;
        if(romData.length > maxRomSize) {
            throw  new IOException("ROM size exceeds available CHIP-8 memory");
        }
        System.arraycopy(romData, 0, memory, 512, romData.length);
    }

    public synchronized void cycle() {
        // Fetch the next two bytes and combines them into one 16-bit opcode
        int opcode = ((memory[pc] & 0xFF) << 8) | (memory[pc + 1] & 0xFF);

        // Increment PC forward by two bytes for the next cycle
        pc = (pc += 2) & 0x0FFF;
        executeOpcode(opcode);
    }

    public synchronized void reset() {
        Main.romLoaded = false;
        initialize();
    }

    public void executeOpcode(int opcode) {
        int firstNibble = opcode & 0xF000;
        int x = (opcode & 0x0F00) >> 8; //
        int y = (opcode & 0x00F0) >> 4; //
        int n = opcode & 0x000F;        //
        int nn = opcode & 0x00FF;       //
        int nnn = opcode & 0x0FFF;      // Memory address

        switch(firstNibble) {
            case 0x0000:
                handle0(opcode);
                break;
            case 0x1000: // 1nnn: jump. pc jumps to nnn
                pc = nnn;
                break;
            case 0x2000: // 2nnn: pushes pc to the stack, them jumps to nnn
                // System.out.println(sp + "Before increment");
                stack[sp] = pc;
                sp++;
                // System.out.println(sp + "After increment");
                pc = nnn;
                break;
            case 0x3000: // 3xnn: skip next instruction if Vx == nn
                if(V[x] == nn) pc += 2;
                break;
            case 0x4000: // 4xnn: skip next instruction if Vx != nn
                if(V[x] != nn) pc += 2;
                break;
            case 0x5000: // 5xy0: skip next instruction if Vx == Vy
                if(n == 0 && V[x] == V[y]) pc += 2;
                break;
            case 0x6000: // 6xnn: sets Vx to nn
                V[x] = nn;
                break;
            case 0x7000: // 7xnn: adds nn to Vx
                V[x] = (V[x] + nn) & 0xFF;
                break;
            case 0x8000:
                handle8(opcode, x, y);
                break;
            case 0x9000: // 9xy0: skip next instruction if Vx!=Vy
                if(n == 0 && V[x] != V[y]) pc += 2;
                break;
            case 0xA000: // Annn: Set index register I to nnn
                I = nnn;
                break;
            case 0xB000: // Bnnn: Jump with offset. Jumps pc to nnn plus the value of V0
                pc = (nnn + V[0]) & 0x0FFF;
                break;
            case 0xC000: // Cxnn: Randomizer. Generates a random number, bitwise ANDs it with the value NN, and puts the result in vx
                V[x] = rand.nextInt(256) & nn;
                break;
            case 0xD000: // Dxyn: Draw n-byte sprite at (Vx, Vy)
                // Getting the starting coordinates of the sprite. Modulo 64 and 32 (Same as bitwise AND 63 and 31) wraps the coordinates around the display
                int startX = V[x] & 63;
                int startY = V[y] & 31;

                // Setting the collision flag to 0. Set it to 1 if any pixel on screen is flipped from on to off (true to false)
                V[0xF] = 0;

                /* Loop through all n rows of the sprite, then the eight bits (pixels/columns).
                 * I is where the sprite data begins.
                 * The starting position wraps around but not actual sprites
                 */
                for(int row = 0; row < n; row++) {

                    int spriteByte = memory[(I + row) & 0x0FFF] & 0xFF;

                    for(int col = 0; col < 8; col++) {
                        int spritePixel = spriteByte & (0x80 >> col);
                        if(spritePixel != 0) {
                            int drawX = startX + col;
                            int drawY = startY + row;
                            if(drawX < 64 && drawY < 32) {
                                int index = screenIndex(drawX, drawY);
                                if(framebuffer[index]) V[0xF] = 1; // Collision checker
                                framebuffer[index] ^= true; // XORs the pixel
                            }
                        }
                    }
                }

                break;
            case 0xE000:
                switch (nn) {
                    case 0x009E: // Ex9E: Skips next instruction if key Vx is pressed
                        if(keys[V[x]]) pc += 2;
                        break;
                    case 0x00A1: // ExA1: Skip next instruction if key Vx is NOT pressed
                        if(!keys[V[x]]) pc += 2;
                        break;
                }
                break;
            case 0xF000:
                handleF(opcode, x);
                break;
            default:
                System.out.printf("""
                        Invalid opcode: %d
                        firstNibble: %d
                        x: %d
                        y: %d
                        n: %d
                        nn: %d
                        nnn: %d
                        """, opcode, firstNibble, x, y, n, nn, nnn);
                break;
        }

    }

    private int screenIndex(int x, int y) {
        return 64 * y + x;
    }

    private void handle0(int opcode) {
        switch (opcode) {
            case 0x0000: // Does nothing :D
                break;
            case 0x00E0: // 00E0: Clear screen
                Arrays.fill(framebuffer, false);
                break;
            case 0x00EE: // 00EE: Return from subroutine
                sp--;
                pc = stack[sp];
                break;
            default:
                break;
        }
    }
    private void handle8(int opcode, int x, int y) {
        switch (opcode & 0x000F) {
            case 0x0000: // 8xy0: sets Vx to Vy
                V[x] = V[y];
                break;
            case 0x0001: // 8xy1: Vx |= Vy bitwise or
                V[x] = (V[x] | V[y]) & 0xFF;
                break;
            case 0x0002: // 8xy2: Vx &= Vy bitwise and
                V[x] = (V[x] & V[y]) & 0xFF;
                break;
            case 0x0003: // 8xy2: Vx ^= Vy bitwise xor
                V[x] = (V[x] ^ V[y]) & 0xFF;
                break;
            case 0x0004: { // 8xy4: Vx += Vy, VF = carry
                int sum = V[x] + V[y];
                V[x] = sum & 0xFF;
                V[0xF] = (sum > 255) ? 1 : 0;
                break;
            }
            case 0x0005: { // // 8xy5: Vx -= Vy, VF = 1 if no underflow, 0 if so
                int vx = V[x];
                int vy = V[y];
                V[x] = (vx - vy) & 0xFF;
                V[0xF] = (vx >= vy) ? 1 : 0;
                break;
            }
            case 0x0006: { // 8xy6: Shifts Vx to the right by one bit
                int flag = V[x] & 0x1;
                V[x] = (V[x] >> 1) & 0xFF;
                V[0xF] = flag;
                break;
            }
            case 0x0007: { // 8xy7: Vx = Vy - Vx, Vf = 1 if no carry, 0 if so
                int vx = V[x];
                int vy = V[y];
                V[x] = (vy - vx) & 0xFF;
                V[0xF] = (vy >= vx) ? 1 : 0;
                break;
            }
            case 0x000E: { // 8xyE: Shifts Vx to the left by one bit
                int flag = (V[x] >> 7) & 0x1;
                V[x] = (V[x] << 1) & 0xFF;
                V[0xF] = flag;
                break;
            }
            default:
                break;
        }
    }
    private void handleF(int opcode, int x) {
        switch(opcode & 0x00FF) {
            case 0x0007: // Fx07: Sets Vx to delay timer
                V[x] = delayTimer;
                break;
            case 0x000A: // Fx0A: Halt until any key is pressed, then store it in Vx
                if (waitingKey == -1) {
                    for (int i = 0; i < 16; i++) {
                        if (keys[i]) {
                            waitingKey = i;
                            break;
                        }
                    }
                    pc -= 2; // Repeat instruction while waiting for release
                } else {
                    if (!keys[waitingKey]) {
                        V[x] = waitingKey;
                        waitingKey = -1;
                    } else {
                        pc -= 2; // Still holding the key down
                    }
                }
                break;
            case 0x0015: // Fx15: Sets delay timer to Vx
                delayTimer = V[x];
                break;
            case 0x0018: // Fx18: Sets sound timer to Vx
                soundTimer = V[x];
                break;
            case 0x001E: // Fx1E: I = I + Vx
                I = (I + (V[x] & 0xFF)) & 0xFFFF;
                break;
            case 0x0029: // Fx29: Set I to font sprite address for hex digit in Vx
                I = 0x050 + ((V[x] & 0x0F) * 5);
                break;
            case 0x0033: //Fx33:  Convert VX into decimal digits and stores them into concurrent memory addresses
                int val = V[x] & 0xFF;

                memory[I & 0xFFF] = (byte)(val / 100);
                memory[(I + 1) & 0xFFF] = (byte)((val / 10) % 10);
                memory[(I + 2) & 0xFFF] = (byte)(val % 10);
                break;
            case 0x0055: // Fx55: Store everything from V0 to VX in memory;
                for(int i = 0; i <= x; i++) {
                    memory[(I + i) & 0x0FFF] = (byte)(V[i] & 0xFF);
                }
                break;
            case 0x0065: // Fx65: Load memory into V0 through VX
                for(int i = 0; i <= x; i++) {
                    V[i] = memory[(I + i) & 0x0FF] & 0xFF;
                }
                break;
            default:
                break;
        }
    }

    public synchronized void updateTimers() {
        if(delayTimer > 0) delayTimer--;
        if(soundTimer > 0) soundTimer--;
    }

    public synchronized void setKey(int keyIndex, boolean isPressed) {
        if(keyIndex >= 0 && keyIndex < 16) keys[keyIndex] = isPressed;
    }
}
