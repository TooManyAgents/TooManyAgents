import type { Particle as ParticleAPI, Registry } from './api/index.js';
interface Packet {
  particle: { type: number }; x: number; y: number; z: number; offsetX: number; offsetY: number; offsetZ: number;
  amount: number; velocityOffset: number; longDistance: boolean;
}
import { Vec3 } from 'vec3';

export function createParticleClass(registry: { particles: Registry['particles']; particlesByName: Registry['particles'] }) {
  return class Particle implements ParticleAPI {
    declare name: string;
    id: number; position: Vec3; offset: Vec3; count: number; movementSpeed: number; longDistanceRender: boolean;
    constructor(id: number, position: Vec3, offset: Vec3, count = 1, movementSpeed = 0, longDistanceRender = false) {
      this.id = id;
      Object.assign(this, registry.particles[id] || registry.particlesByName[id]);
      this.position = position;
      this.offset = offset;
      this.count = count;
      this.movementSpeed = movementSpeed;
      this.longDistanceRender = longDistanceRender;
    }

    static fromNetwork(packet: Packet) {
      return new Particle(packet.particle.type,
        new Vec3(packet.x, packet.y, packet.z),
        new Vec3(packet.offsetX, packet.offsetY, packet.offsetZ),
        packet.amount, packet.velocityOffset, packet.longDistance);
    }
  };
}
